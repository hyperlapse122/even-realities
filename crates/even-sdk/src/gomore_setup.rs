//! Generation-scoped R1 health setup. Secret persistence remains platform-owned.
use crate::{CompanionSession, LinkPhase, Pending, R1ActionPhase, Result, SdkError, State};

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default, uniffi::Enum)]
pub enum GoMoreSetupPhase {
    #[default]
    Idle,
    CheckingStatus,
    WaitingForKey,
    ApplyingKey,
    ReadingFirmware,
    ReadingDaily,
    Complete,
    Failed,
}

#[derive(Debug, Clone, Default, uniffi::Record)]
pub struct GoMoreSetupSnapshot {
    pub enabled: bool,
    pub generation: u64,
    pub phase: GoMoreSetupPhase,
    pub error: Option<String>,
    /// Attempt that received a matching successful key ACK, retained across follow-up reads.
    pub confirmed_key_attempt_id: Option<u64>,
}

#[derive(Debug, Default)]
pub(crate) struct GoMoreSetup {
    pub view: GoMoreSetupSnapshot,
    attempt: u64,
}

impl State {
    fn gomore_start_request(
        &mut self,
        phase: GoMoreSetupPhase,
        module: u8,
        cmd: u8,
        sub: u8,
        data: Vec<u8>,
        status: u8,
    ) -> Result<()> {
        self.send_r1_action(module, cmd, sub, data, status)?;
        self.gomore_setup.attempt = self.ring_state.action.attempt_id;
        self.gomore_setup.view.phase = phase;
        self.gomore_setup.view.error = None;
        Ok(())
    }

    fn gomore_begin_daily(&mut self, version: &str) -> Result<()> {
        if self.links[2].snapshot.phase != LinkPhase::Ready
            || self.links[2].pending.is_some()
            || self.ring_flow.is_some()
        {
            return Err(SdkError::InvalidState {
                detail: "R1 is not ready or another request is pending".into(),
            });
        }
        let attempt_id = self
            .ring_state
            .action
            .attempt_id
            .checked_add(1)
            .ok_or_else(|| SdkError::InvalidState {
                detail: "R1 action identifier exhausted".into(),
            })?;
        self.write_r1(2, 5, 1, vec![0; 4], 0, false)?;
        self.links[2].pending = Some(Pending::R1Daily {
            cmd: 5,
            serial: self.serial,
            include_temperature: version != "2.5.0.0005" && version != "2.5.1.0007",
        });
        self.links[2].pending_since_ms = None;
        self.ring_state.action = crate::R1ActionStatus {
            attempt_id,
            generation: self.links[2].snapshot.generation,
            module: 2,
            cmd: 5,
            sub: 1,
            serial: self.serial,
            phase: R1ActionPhase::Pending,
            ..Default::default()
        };
        self.gomore_setup.attempt = attempt_id;
        self.gomore_setup.view.phase = GoMoreSetupPhase::ReadingDaily;
        Ok(())
    }

    fn gomore_fail(&mut self, detail: String) {
        self.gomore_setup.view.phase = GoMoreSetupPhase::Failed;
        self.gomore_setup.view.error = Some(detail);
    }

    pub(crate) fn gomore_setup_tick(&mut self) {
        if !self.gomore_setup.view.enabled {
            return;
        }
        let link = &self.links[2].snapshot;
        if link.phase != LinkPhase::Ready {
            if (matches!(link.phase, LinkPhase::Idle | LinkPhase::Failed)
                || self.gomore_setup.view.generation != link.generation)
                && self.gomore_setup.view.phase != GoMoreSetupPhase::Idle
            {
                self.gomore_setup.view.phase = GoMoreSetupPhase::Idle;
                self.gomore_setup.view.generation = 0;
                self.gomore_setup.view.error = None;
                self.gomore_setup.view.confirmed_key_attempt_id = None;
            }
            return;
        }
        let generation = link.generation;
        if self.gomore_setup.view.generation != generation {
            if self.links[2].pending.is_some() || self.ring_flow.is_some() {
                return;
            }
            self.gomore_setup.view.generation = generation;
            if let Err(error) =
                self.gomore_start_request(GoMoreSetupPhase::CheckingStatus, 1, 0, 11, vec![], 0)
            {
                self.gomore_fail(error.to_string());
            }
            return;
        }
        let phase = self.gomore_setup.view.phase;
        if !matches!(
            phase,
            GoMoreSetupPhase::CheckingStatus
                | GoMoreSetupPhase::ApplyingKey
                | GoMoreSetupPhase::ReadingFirmware
                | GoMoreSetupPhase::ReadingDaily
        ) {
            return;
        }
        let action = &self.ring_state.action;
        if action.attempt_id != self.gomore_setup.attempt || action.generation != generation {
            self.gomore_fail("R1 health setup was superseded".into());
            return;
        }
        match action.phase {
            R1ActionPhase::Pending => return,
            R1ActionPhase::Succeeded => (),
            _ => {
                self.gomore_fail(
                    action
                        .error
                        .clone()
                        .unwrap_or_else(|| "R1 health setup failed".into()),
                );
                return;
            }
        }
        match phase {
            GoMoreSetupPhase::CheckingStatus => {
                match action.provisioning.as_ref().map(|info| info.status) {
                    Some(0) => {
                        if let Err(error) = self.gomore_start_request(
                            GoMoreSetupPhase::ReadingFirmware,
                            1,
                            0,
                            2,
                            vec![],
                            0,
                        ) {
                            self.gomore_fail(error.to_string());
                        }
                    }
                    Some(1) => self.gomore_setup.view.phase = GoMoreSetupPhase::WaitingForKey,
                    _ => self.gomore_fail("R1 returned an unsupported provisioning status".into()),
                }
            }
            GoMoreSetupPhase::ApplyingKey => {
                self.gomore_setup.view.confirmed_key_attempt_id = Some(self.gomore_setup.attempt);
                if let Err(error) =
                    self.gomore_start_request(GoMoreSetupPhase::ReadingFirmware, 1, 0, 2, vec![], 0)
                {
                    self.gomore_fail(error.to_string());
                }
            }
            GoMoreSetupPhase::ReadingFirmware => {
                if let Some(version) = action.firmware_version.clone() {
                    if let Err(error) = self.gomore_begin_daily(&version) {
                        self.gomore_fail(error.to_string());
                    }
                } else {
                    self.gomore_fail("R1 firmware version was not reported".into());
                }
            }
            GoMoreSetupPhase::ReadingDaily => {
                self.gomore_setup.view.phase = GoMoreSetupPhase::Complete
            }
            _ => (),
        }
    }
}

#[uniffi::export]
impl CompanionSession {
    pub fn set_gomore_auto_setup_enabled(&self, enabled: bool) -> Result<()> {
        let mut s = self.inner.lock().unwrap();
        s.ensure_open()?;
        if s.gomore_setup.view.enabled == enabled {
            return Ok(());
        }
        s.gomore_setup.view = GoMoreSetupSnapshot {
            enabled,
            ..Default::default()
        };
        Ok(())
    }
    pub fn gomore_setup(&self) -> GoMoreSetupSnapshot {
        self.inner.lock().unwrap().gomore_setup.view.clone()
    }
    /// Send an existing caller-supplied key; the SDK does not persist it.
    pub fn submit_gomore_setup_key(&self, key: String) -> Result<u64> {
        let mut s = self.inner.lock().unwrap();
        s.ensure_open()?;
        if !s.gomore_setup.view.enabled
            || s.links[2].snapshot.phase != LinkPhase::Ready
            || s.gomore_setup.view.generation != s.links[2].snapshot.generation
        {
            return Err(SdkError::InvalidState {
                detail: "R1 health setup is not active for this connection".into(),
            });
        }
        if !matches!(
            s.gomore_setup.view.phase,
            GoMoreSetupPhase::WaitingForKey | GoMoreSetupPhase::Complete | GoMoreSetupPhase::Failed
        ) {
            return Err(SdkError::InvalidState {
                detail: "R1 health setup is busy".into(),
            });
        }
        let key = key.trim();
        if key.len() != 64 || !key.is_ascii() {
            return Err(SdkError::InvalidInput {
                detail: "GoMore key must be exactly 64 ASCII bytes".into(),
            });
        }
        let mut data = vec![64];
        data.extend_from_slice(key.as_bytes());
        s.gomore_setup.view.confirmed_key_attempt_id = None;
        s.gomore_start_request(GoMoreSetupPhase::ApplyingKey, 1, 0, 12, data, 2)?;
        Ok(s.gomore_setup.attempt)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{DeviceRole, R1_NOTIFY, r1};
    fn ready() -> CompanionSession {
        let session = CompanionSession::new();
        {
            let mut s = session.inner.lock().unwrap();
            s.links[2].snapshot.phase = LinkPhase::Ready;
            s.links[2].snapshot.generation = 5;
        }
        session.set_gomore_auto_setup_enabled(true).unwrap();
        session
    }
    fn take(s: &CompanionSession, module: u8, cmd: u8, sub: u8) -> r1::R1Frame {
        let effect = s.drain_effects().pop().unwrap();
        let frame = r1::decode_frame_struct(&effect.data, None, true, true).unwrap();
        assert_eq!((frame.module, frame.cmd, frame.sub), (module, cmd, sub));
        frame
    }
    fn ack(s: &CompanionSession, frame: &r1::R1Frame, data: &[u8], status: u8) {
        let bytes = r1::encode_v2(
            frame.module,
            frame.cmd,
            frame.sub,
            data,
            frame.serial,
            status,
            "firmware",
        )
        .unwrap();
        s.receive_notification(DeviceRole::R1, 5, R1_NOTIFY.into(), bytes, 1)
            .unwrap();
    }
    #[test]
    fn status_zero_reads_version_and_daily_once_per_generation() {
        let s = ready();
        s.tick(0).unwrap();
        let status = take(&s, 1, 0, 11);
        ack(&s, &status, b"\0\x42ring-id\0", 3);
        s.tick(1).unwrap();
        let version = take(&s, 1, 0, 2);
        ack(&s, &version, b"9.0.0.0001", 3);
        s.tick(2).unwrap();
        for cmd in [5, 6, 3] {
            let daily = take(&s, 2, cmd, 1);
            assert_eq!(daily.payload, vec![0; 4]);
            ack(&s, &daily, &[], 3);
        }
        s.tick(3).unwrap();
        assert_eq!(s.gomore_setup().phase, GoMoreSetupPhase::Complete);
        s.set_gomore_auto_setup_enabled(true).unwrap();
        s.tick(4).unwrap();
        assert!(s.drain_effects().is_empty());
        {
            let mut state = s.inner.lock().unwrap();
            state.links[2].snapshot.phase = LinkPhase::SyncingTime;
        }
        s.tick(5).unwrap();
        {
            let mut state = s.inner.lock().unwrap();
            state.links[2].snapshot.phase = LinkPhase::Ready;
        }
        s.tick(6).unwrap();
        assert_eq!(s.gomore_setup().phase, GoMoreSetupPhase::Complete);
        assert!(s.drain_effects().is_empty());
    }
    #[test]
    fn key_wait_requires_explicit_input_and_matching_ack_before_daily() {
        let s = ready();
        s.tick(0).unwrap();
        let status = take(&s, 1, 0, 11);
        ack(&s, &status, b"\x01\x42ring-id\0", 3);
        s.tick(1).unwrap();
        assert_eq!(s.gomore_setup().phase, GoMoreSetupPhase::WaitingForKey);
        s.tick(2).unwrap();
        assert!(s.drain_effects().is_empty());
        let supplied = "x".repeat(64);
        let attempt = s.submit_gomore_setup_key(supplied.clone()).unwrap();
        let key = take(&s, 1, 0, 12);
        assert!(!format!("{:?}", s.gomore_setup()).contains(&supplied));
        assert!(!format!("{:?}", s.snapshot()).contains(&supplied));
        assert!(!format!("{:?}", s.session_diagnostics()).contains(&supplied));
        let stale = r1::encode_v2(1, 0, 12, &[], key.serial + 1, 3, "firmware").unwrap();
        s.receive_notification(DeviceRole::R1, 5, R1_NOTIFY.into(), stale, 2)
            .unwrap();
        s.tick(3).unwrap();
        assert!(s.drain_effects().is_empty());
        ack(&s, &key, &[], 3);
        s.tick(4).unwrap();
        assert_eq!(s.gomore_setup().confirmed_key_attempt_id, Some(attempt));
        let version = take(&s, 1, 0, 2);
        assert_eq!(s.gomore_setup().phase, GoMoreSetupPhase::ReadingFirmware);
        ack(&s, &version, b"9.0.0.0001", 3);
        s.tick(5).unwrap();
        for cmd in [5, 6, 3] {
            let daily = take(&s, 2, cmd, 1);
            ack(&s, &daily, &[], 3);
        }
        s.tick(6).unwrap();
        assert_eq!(s.gomore_setup().phase, GoMoreSetupPhase::Complete);
        assert_eq!(s.gomore_setup().confirmed_key_attempt_id, Some(attempt));
    }
    #[test]
    fn stock_firmware_skips_unacknowledged_temperature_request() {
        let s = ready();
        s.tick(0).unwrap();
        let status = take(&s, 1, 0, 11);
        ack(&s, &status, b"\0\x42ring-id\0", 3);
        s.tick(1).unwrap();
        let version = take(&s, 1, 0, 2);
        ack(&s, &version, b"2.5.1.0007", 3);
        s.tick(2).unwrap();
        for cmd in [5, 6] {
            let daily = take(&s, 2, cmd, 1);
            ack(&s, &daily, &[], 3);
        }
        s.tick(3).unwrap();
        assert_eq!(s.gomore_setup().phase, GoMoreSetupPhase::Complete);
        assert!(s.drain_effects().is_empty());
    }

    #[test]
    fn rejected_or_disconnected_key_never_confirms_and_new_generation_rechecks() {
        for disconnect in [false, true] {
            let s = ready();
            s.tick(0).unwrap();
            let status = take(&s, 1, 0, 11);
            ack(&s, &status, b"\x01\x42ring-id\0", 3);
            s.tick(1).unwrap();
            assert!(s.submit_gomore_setup_key("short".into()).is_err());
            s.submit_gomore_setup_key("x".repeat(64)).unwrap();
            let key = take(&s, 1, 0, 12);
            if disconnect {
                s.disconnect(DeviceRole::R1).unwrap();
                s.drain_effects();
                s.tick(2).unwrap();
                assert_eq!(s.gomore_setup().phase, GoMoreSetupPhase::Idle);
                {
                    let mut state = s.inner.lock().unwrap();
                    state.links[2].snapshot.phase = LinkPhase::Ready;
                    state.links[2].snapshot.generation = 6;
                }
                s.tick(3).unwrap();
                take(&s, 1, 0, 11);
            } else {
                ack(&s, &key, &[], 7);
                s.tick(2).unwrap();
                assert_eq!(s.gomore_setup().phase, GoMoreSetupPhase::Failed);
                assert!(s.drain_effects().is_empty());
            }
            assert_eq!(s.gomore_setup().confirmed_key_attempt_id, None);
        }
    }
}
