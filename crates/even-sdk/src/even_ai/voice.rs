use super::{Conversation, invalid, num};
use crate::{
    DeviceRole, LinkPhase, Result, SdkError, State, get_bytes, get_varint, hub_page, package,
    parse_fields,
};
use even_protocol::g2::services as wire;
use serde_json::{Value, json};

const PCM_LIMIT: usize = 256 * 1024;
const ACK_TIMEOUT_MS: i64 = 2_000;
const VAD_TIMEOUT_MS: i64 = 8_000;
const SILENCE_BYTES: usize = 16_000;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum Stage {
    Page { retry: bool },
    Enable { retry: bool },
    Disable,
}

impl Stage {
    fn response(self) -> (u64, u64, u64) {
        match self {
            Self::Page { .. } => (1, 4, 0),
            Self::Enable { .. } => (16, 19, 1),
            Self::Disable => (16, 19, 0),
        }
    }
}

#[derive(Debug)]
struct Waiter {
    stage: Stage,
    magic: u8,
    deadline: i64,
}

enum CaptureKind {
    Timed { duration: i64, owns_mic: bool },
    Vad,
}

struct Capture {
    kind: CaptureKind,
    deadline: Option<i64>,
    pcm: Vec<u8>,
}

#[derive(Default)]
pub(super) struct Voice {
    pending: Option<Waiter>,
    capture: Option<Capture>,
    ready_pcm: Option<Vec<u8>>,
    recent: Vec<u8>,
    speech: Vec<u8>,
    silence: usize,
    audio_due: Option<i64>,
    pub(super) armed: bool,
    pub(super) streaming: bool,
    pub(super) stopped: bool,
    pub(super) native_wake: bool,
    pub(super) auto_capture: bool,
    published_at: Option<i64>,
    unpublished: bool,
    published: Value,
}

impl std::fmt::Debug for Voice {
    fn fmt(&self, formatter: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        formatter
            .debug_struct("Voice")
            .field("pending", &self.pending)
            .field("armed", &self.armed)
            .field("streaming", &self.streaming)
            .finish_non_exhaustive()
    }
}

fn append_bounded(buffer: &mut Vec<u8>, pcm: &[u8]) {
    let pcm = &pcm[pcm.len().saturating_sub(PCM_LIMIT)..];
    buffer.drain(..(buffer.len() + pcm.len()).saturating_sub(PCM_LIMIT));
    buffer.extend_from_slice(pcm);
}

fn has_energy(pcm: &[u8], minimum: usize) -> bool {
    pcm.as_chunks::<2>()
        .0
        .iter()
        .filter(|bytes| i16::from_le_bytes([bytes[0], bytes[1]]).unsigned_abs() >= 256)
        .take(minimum)
        .count()
        == minimum
}

impl Voice {
    pub(super) fn reserves_magic(&self, magic: u8) -> bool {
        self.pending
            .as_ref()
            .is_some_and(|pending| pending.magic == magic)
    }

    pub(super) fn clear_capture(&mut self) {
        self.capture = None;
        self.ready_pcm = None;
    }
}
impl Conversation {
    pub(super) fn microphone_state(&self) -> Value {
        json!({
            "armed": self.voice.armed, "streaming": self.voice.streaming,
            "pending": self.voice.pending.is_some(), "capturing": self.voice.capture.is_some(),
            "captureReady": self.voice.ready_pcm.is_some(), "stats": self.voice.published
        })
    }

    pub(super) fn take_pcm(&mut self) -> Option<Vec<u8>> {
        self.voice.ready_pcm.take()
    }
}

impl State {
    pub(in crate::even_ai) fn voice_on_wake(&mut self, now: i64) {
        self.ai.voice.native_wake = self.links[0].snapshot.device_id == "g2_r";
        self.ai.voice.stopped = false;
        self.ai.voice.recent.clear();
        self.ai.voice.speech.clear();
        self.ai.voice.silence = 0;
        if self.ai.voice.native_wake {
            self.ai.voice.audio_due = None;
        } else {
            self.ai.voice.audio_due = Some(now.saturating_add(180));
        }
    }

    pub(in crate::even_ai) fn voice_tick(&mut self, now: i64) -> Result<()> {
        if self.ai.voice.unpublished
            && self
                .ai
                .voice
                .published_at
                .is_none_or(|at| now.saturating_sub(at) >= 100)
        {
            self.publish_microphone(now)?;
        }
        if self
            .ai
            .voice
            .pending
            .as_ref()
            .is_some_and(|waiter| now >= waiter.deadline)
        {
            self.voice_failed("evenhub_audio_timeout");
        }
        if self.ai.voice.audio_due.is_some_and(|due| now >= due) {
            self.ai.voice.audio_due = None;
            if self.links[1].snapshot.phase == LinkPhase::Ready && self.ai.voice.pending.is_none() {
                self.start_audio(now)?;
            }
        }
        if self
            .ai
            .voice
            .capture
            .as_ref()
            .and_then(|capture| capture.deadline)
            .is_some_and(|deadline| now >= deadline)
        {
            let vad = self
                .ai
                .voice
                .capture
                .as_ref()
                .is_some_and(|capture| matches!(capture.kind, CaptureKind::Vad));
            self.finish_capture(if vad { Some("vad_timeout") } else { None }, now)?;
        }
        Ok(())
    }

    fn publish_microphone(&mut self, now: i64) -> Result<()> {
        self.ai.voice.published = self.ai.microphone.stats().map_err(super::audio_error)?;
        self.ai.voice.published_at = Some(now);
        self.ai.voice.unpublished = false;
        Ok(())
    }

    pub(in crate::even_ai) fn voice_action(
        &mut self,
        action: &str,
        p: &Value,
        now: i64,
    ) -> Result<()> {
        match action {
            "audio-start" => self.start_audio(now),
            "audio-stop" => self.stop_audio(now),
            "reset-mic-pcm" => {
                self.ai.voice.capture = None;
                self.ai.voice.ready_pcm = None;
                self.ai.voice.recent.clear();
                self.ai.voice.speech.clear();
                self.ai.voice.silence = 0;
                self.ai.microphone.reset().map_err(super::audio_error)?;
                self.publish_microphone(now)
            }
            "start-capture" => {
                self.require_left_mic()?;
                if self.ai.voice.capture.is_some() {
                    return Err(invalid("capture already in progress"));
                }
                let duration = num(p, "durationMs", 2_000)?;
                if !(1..=VAD_TIMEOUT_MS).contains(&duration) {
                    return Err(invalid("invalid durationMs"));
                }
                let ready = self.ai.voice.armed || self.ai.voice.streaming;
                let owns_mic = !ready
                    && self
                        .ai
                        .voice
                        .pending
                        .as_ref()
                        .is_none_or(|pending| pending.stage == Stage::Disable)
                    && !self.ai.voice.native_wake;
                if owns_mic {
                    self.start_audio(now)?;
                }
                self.ai.voice.ready_pcm = None;
                self.ai.voice.capture = Some(Capture {
                    kind: CaptureKind::Timed { duration, owns_mic },
                    deadline: (ready || self.ai.voice.native_wake)
                        .then(|| now.saturating_add(duration)),
                    pcm: Vec::new(),
                });
                Ok(())
            }
            "cancel-capture" => self.finish_capture(Some("capture_cancelled"), now),
            "capture-recent" => {
                self.require_left_mic()?;
                if !self.ai.voice.native_wake || !self.ai.is_active() {
                    return Err(invalid("a firmware wake is required for recent capture"));
                }
                if self.ai.voice.ready_pcm.is_some() || self.ai.local_reply_pending() {
                    return Err(invalid("a voice response is already in progress"));
                }
                let recent = &self.ai.voice.recent;
                if !has_energy(recent, 160) {
                    let error = if recent.is_empty() {
                        "no_recent_audio"
                    } else {
                        "recent_audio_too_quiet"
                    };
                    self.ai.error = Some(error.into());
                    return Err(invalid(error));
                }
                self.ai.voice.capture = None;
                self.ai.voice.ready_pcm = Some(std::mem::take(&mut self.ai.voice.recent));
                self.ai.voice.speech.clear();
                self.ai.voice.silence = 0;
                self.ai.error = None;
                Ok(())
            }
            "set-auto-capture" => {
                self.ai.voice.auto_capture = crate::required_bool(p, "enable")?;
                self.ai.voice.speech.clear();
                self.ai.voice.silence = 0;
                Ok(())
            }
            _ => unreachable!(),
        }
    }

    fn require_left_mic(&self) -> Result<()> {
        if self.links[1].snapshot.phase == LinkPhase::Ready {
            Ok(())
        } else {
            Err(SdkError::InvalidState {
                detail: "left G2 lens is required for audio".into(),
            })
        }
    }

    fn start_audio(&mut self, now: i64) -> Result<()> {
        self.require_left_mic()?;
        if self.ai.voice.armed || self.ai.voice.streaming || self.ai.voice.native_wake {
            return Ok(());
        }
        if self
            .ai
            .voice
            .pending
            .as_ref()
            .is_some_and(|pending| pending.stage != Stage::Disable)
        {
            return Ok(());
        }
        let stage = if self.hub.page_open {
            Stage::Enable { retry: true }
        } else {
            Stage::Page { retry: true }
        };
        self.send_voice_stage(stage, now)?;
        self.ai.voice.stopped = false;
        self.ai.error = None;
        Ok(())
    }

    fn send_voice_stage(&mut self, stage: Stage, now: i64) -> Result<()> {
        if stage != Stage::Disable && (self.links[0].pending.is_some() || self.hub.active) {
            return Err(SdkError::InvalidState {
                detail: "EvenHub is busy".into(),
            });
        }
        let magic = self.next_magic().inspect_err(|error| {
            self.ai.error = Some(error.to_string());
            self.log_session_status("g2_magic_exhausted", DeviceRole::G2Right, 0, 0);
        })?;
        let payload = match stage {
            Stage::Page { .. } => package(0, magic, 3, &hub_page("Even AI", "")),
            Stage::Enable { .. } => wire::evenhub_audio_ctr(true, magic.into()),
            Stage::Disable => wire::evenhub_audio_ctr(false, magic.into()),
        };
        self.write_g2(DeviceRole::G2Right, 0xe0, payload, true)?;
        self.ai.voice.pending = Some(Waiter {
            stage,
            magic,
            deadline: now.saturating_add(ACK_TIMEOUT_MS),
        });
        Ok(())
    }

    pub(in crate::even_ai) fn stop_audio(&mut self, now: i64) -> Result<()> {
        if self
            .ai
            .voice
            .pending
            .as_ref()
            .is_some_and(|waiter| waiter.stage == Stage::Disable)
        {
            return Ok(());
        }
        let should_disable = !self.ai.voice.native_wake
            && (self.ai.voice.armed
                || self.ai.voice.streaming
                || self
                    .ai
                    .voice
                    .pending
                    .as_ref()
                    .is_some_and(|waiter| matches!(waiter.stage, Stage::Enable { .. })));
        self.ai.voice.audio_due = None;
        self.ai.voice.pending = None;
        self.ai.voice.armed = false;
        self.ai.voice.streaming = false;
        self.ai.voice.stopped = true;
        self.ai.voice.capture = None;
        self.ai.voice.recent.clear();
        self.ai.voice.speech.clear();
        self.ai.voice.silence = 0;
        self.ai
            .microphone
            .end_session()
            .map_err(super::audio_error)?;
        if should_disable {
            self.send_voice_stage(Stage::Disable, now)?;
        }
        Ok(())
    }

    fn voice_failed(&mut self, error: &str) {
        self.ai.voice.pending = None;
        self.ai.voice.capture = None;
        self.ai.voice.armed = false;
        self.ai.voice.streaming = false;
        self.ai.voice.stopped = true;
        self.ai.error = Some(error.to_owned());
    }

    pub(crate) fn ai_hub_receive(&mut self, payload: &[u8], now: i64) -> Result<()> {
        self.ai.last_clock = Some(self.ai_clock().max(now));
        let Some(waiter) = self.ai.voice.pending.as_ref() else {
            return Ok(());
        };
        let fields = parse_fields(payload)?;
        let (command, field, expected) = waiter.stage.response();
        if get_varint(&fields, 2) != Some(waiter.magic.into())
            || get_varint(&fields, 1) != Some(command)
        {
            return Ok(());
        }
        let Some(body) = get_bytes(&fields, field) else {
            return Ok(());
        };
        let code = get_varint(&parse_fields(body)?, 1).unwrap_or(0);
        if now >= waiter.deadline {
            self.voice_failed("evenhub_audio_timeout");
            return Ok(());
        }
        let stage = waiter.stage;
        self.ai.voice.pending = None;
        if code != expected {
            if matches!(stage, Stage::Enable { retry: true }) {
                self.hub.page_open = false;
                if let Err(error) = self.send_voice_stage(Stage::Page { retry: false }, now) {
                    self.voice_failed("evenhub_audio_rejected");
                    return Err(error);
                }
            } else {
                self.voice_failed("evenhub_audio_rejected");
            }
            return Ok(());
        }
        match stage {
            Stage::Page { retry } => {
                self.hub.page_open = true;
                if let Err(error) = self.send_voice_stage(Stage::Enable { retry }, now) {
                    self.voice_failed("evenhub_audio_start_failed");
                    return Err(error);
                }
            }
            Stage::Enable { .. } => {
                self.ai.voice.armed = true;
                self.start_timed_capture(now);
            }
            Stage::Disable => {}
        }
        Ok(())
    }

    fn start_timed_capture(&mut self, now: i64) {
        if let Some(capture) = self.ai.voice.capture.as_mut()
            && capture.deadline.is_none()
            && let CaptureKind::Timed { duration, .. } = capture.kind
        {
            capture.deadline = Some(now.saturating_add(duration));
        }
    }

    pub(in crate::even_ai) fn reject_audio(&mut self, payload: &[u8], code: u64) -> Result<bool> {
        let Some(waiter) = self.ai.voice.pending.as_ref() else {
            return Ok(false);
        };
        let Ok(fields) = parse_fields(payload) else {
            return Ok(false);
        };
        let (command, field, _) = waiter.stage.response();
        if get_varint(&fields, 2) != Some(waiter.magic.into())
            || get_varint(&fields, 1) != Some(command)
            || get_bytes(&fields, field).is_none()
        {
            return Ok(false);
        }
        self.voice_failed(&format!("g2_result_code: {code}"));
        Ok(true)
    }

    pub(crate) fn ai_left_disconnected(&mut self) {
        self.ai.voice = Voice {
            stopped: self.ai.voice.stopped,
            auto_capture: self.ai.voice.auto_capture,
            native_wake: self.ai.voice.native_wake,
            ..Voice::default()
        };
        let _ = self.ai.microphone.end_session();
        let _ = self.publish_microphone(self.ai_clock());
    }

    pub(crate) fn ai_microphone(&mut self, raw: &[u8], now: i64) -> Result<()> {
        self.ai.last_clock = Some(self.ai_clock().max(now));
        self.voice_tick(now)?;
        let Some(packet) = self
            .ai
            .microphone
            .process_packet(raw, now)
            .map_err(super::audio_error)?
        else {
            return Ok(());
        };
        self.ai.voice.unpublished = true;
        if !self.ai.voice.stopped {
            self.ai.voice.streaming = true;
            if let Some(decoded) = packet.decoded {
                self.capture_pcm(&decoded.pcm);
            }
        }
        if self
            .ai
            .voice
            .published_at
            .is_none_or(|at| now.saturating_sub(at) >= 100)
        {
            self.publish_microphone(now)?;
        }
        Ok(())
    }

    fn capture_pcm(&mut self, pcm: &[u8]) {
        let native = self.ai.voice.native_wake && self.ai.is_active();
        if native {
            append_bounded(&mut self.ai.voice.recent, pcm);
        }
        if let Some(capture) = self.ai.voice.capture.as_mut() {
            if capture.deadline.is_some() {
                append_bounded(&mut capture.pcm, pcm);
            }
            return;
        }
        if !native {
            return;
        }
        if !self.ai.voice.auto_capture
            || self.ai.voice.ready_pcm.is_some()
            || self.ai.local_reply_pending()
        {
            return;
        }
        if has_energy(pcm, 8) {
            self.ai.voice.silence = 0;
        } else if self.ai.voice.speech.is_empty() {
            return;
        } else {
            self.ai.voice.silence += pcm.len();
        }
        append_bounded(&mut self.ai.voice.speech, pcm);
        if self.ai.voice.silence >= SILENCE_BYTES {
            self.ai.voice.ready_pcm = Some(std::mem::take(&mut self.ai.voice.speech));
            self.ai.voice.recent.clear();
            self.ai.voice.silence = 0;
        }
    }

    pub(in crate::even_ai) fn voice_vad(&mut self, status: u64, now: i64) -> Result<()> {
        let explicit = self
            .ai
            .voice
            .capture
            .as_ref()
            .is_some_and(|capture| matches!(capture.kind, CaptureKind::Timed { .. }));
        if explicit
            || self.ai.voice.stopped
            || !self.ai.voice.auto_capture
            || self.ai.voice.ready_pcm.is_some()
            || self.ai.local_reply_pending()
        {
            return Ok(());
        }
        match status {
            1 => {
                self.ai.voice.speech.clear();
                self.ai.voice.silence = 0;
                self.ai.voice.capture = Some(Capture {
                    kind: CaptureKind::Vad,
                    deadline: Some(now.saturating_add(VAD_TIMEOUT_MS)),
                    pcm: Vec::new(),
                });
            }
            2 => {
                if self.ai.voice.capture.is_some() && self.ai.voice.native_wake {
                    self.ai.voice.recent.clear();
                }
                self.finish_capture(None, now)?;
                self.ai.voice.speech.clear();
                self.ai.voice.silence = 0;
            }
            3 => self.finish_capture(Some("vad_timeout"), now)?,
            _ => {}
        }
        Ok(())
    }

    fn finish_capture(&mut self, error: Option<&str>, now: i64) -> Result<()> {
        let Some(capture) = self.ai.voice.capture.take() else {
            return Ok(());
        };
        let owns_mic = matches!(capture.kind, CaptureKind::Timed { owns_mic: true, .. });
        if let Some(error) = error.or(capture.pcm.is_empty().then_some("no_fresh_audio")) {
            self.ai.error = Some(error.to_owned());
        } else {
            self.ai.voice.ready_pcm = Some(capture.pcm);
        }
        if owns_mic {
            self.stop_audio(now)?;
        }
        Ok(())
    }
}
