use even_protocol::{
    g2::{frame as g2, services},
    gatt::uuid::{
        G2_CONTROL_NOTIFY, G2_CONTROL_WRITE, G2_FILE_NOTIFY, G2_RENDER_NOTIFY, R1_MAIN_NOTIFY,
        R1_MAIN_WRITE,
    },
    proto::fields::Reader,
    r1::frame as r1,
};
use even_sdk::{
    BondState, CompanionSession, DeviceRole, EffectKind, LinkPhase, LinkSnapshot, SdkError,
    TransportEffect,
};
use serde_json::json;

const RIGHT: DeviceRole = DeviceRole::G2Right;
const LEFT: DeviceRole = DeviceRole::G2Left;
const RING: DeviceRole = DeviceRole::R1;
const MTU: u16 = 247;
const UNIX_SEC: u32 = 1_797_563_045;
const TIME_SYNC: &str = "action.console.ring-time-sync";
const BRIGHTNESS: &str = "action.settings.g2-set-brightness";

fn session() -> CompanionSession {
    let session = CompanionSession::new();
    session.set_clock(UNIX_SEC.into(), 330).unwrap();
    session
}

fn link(session: &CompanionSession, role: DeviceRole) -> LinkSnapshot {
    session
        .snapshot()
        .links
        .into_iter()
        .find(|link| link.role == role)
        .unwrap()
}

fn take(session: &CompanionSession, role: Option<DeviceRole>, kind: EffectKind) -> TransportEffect {
    let effects = session.drain_effects();
    assert_eq!(effects.len(), 1, "{effects:?}");
    let effect = effects.into_iter().next().unwrap();
    assert_eq!((effect.role, effect.kind), (role, kind));
    effect
}

fn subscribe_effect(session: &CompanionSession, role: DeviceRole, generation: u64, uuid: &str) {
    let effect = take(session, Some(role), EffectKind::Subscribe);
    assert_eq!(
        (effect.generation, effect.characteristic.as_str()),
        (generation, uuid)
    );
}

fn start_subscription(session: &CompanionSession, role: DeviceRole, generation: u64) {
    session.report_connected(role, generation, MTU).unwrap();
    let uuid = if role == RING {
        R1_MAIN_NOTIFY
    } else {
        G2_CONTROL_NOTIFY
    };
    subscribe_effect(session, role, generation, uuid);
}

fn finish_subscription(session: &CompanionSession, role: DeviceRole, generation: u64) {
    session.report_subscribed(role, generation, None).unwrap();
    let second = match role {
        RIGHT => G2_FILE_NOTIFY,
        LEFT => G2_RENDER_NOTIFY,
        RING => return,
    };
    subscribe_effect(session, role, generation, second);
    session.report_subscribed(role, generation, None).unwrap();
}

fn attach(session: &CompanionSession, role: DeviceRole, id: &str) -> u64 {
    session.connect(role, id.into()).unwrap();
    let generation = take(session, Some(role), EffectKind::Connect).generation;
    start_subscription(session, role, generation);
    finish_subscription(session, role, generation);
    generation
}

fn complete_write(session: &CompanionSession, effect: &TransportEffect) {
    session
        .report_effect_result(effect.effect_id, effect.generation, None)
        .unwrap();
}

fn receive_ring(session: &CompanionSession, generation: u64, packet: Vec<u8>, now: i64) {
    session
        .receive_notification(RING, generation, R1_MAIN_NOTIFY.into(), packet, now)
        .unwrap();
}

fn decode_ring_write(
    session: &CompanionSession,
    effect: TransportEffect,
    generation: u64,
    sub: u8,
) -> r1::R1Frame {
    assert_eq!(
        (effect.generation, effect.characteristic.as_str()),
        (generation, R1_MAIN_WRITE)
    );
    let packet = r1::decode_frame_struct(&effect.data, None, true, true).unwrap();
    assert_eq!((packet.module, packet.cmd, packet.sub), (1, 0, sub));
    assert_eq!(packet.variant, "firmware");
    complete_write(session, &effect);
    packet
}

fn ring_request(session: &CompanionSession, generation: u64, sub: u8) -> r1::R1Frame {
    decode_ring_write(
        session,
        take(session, Some(RING), EffectKind::Write),
        generation,
        sub,
    )
}

fn ring_ack(
    session: &CompanionSession,
    generation: u64,
    request: &r1::R1Frame,
    status: u8,
    now: i64,
) {
    let packet = r1::encode_ack(request, &[], status, "firmware", None).unwrap();
    receive_ring(session, generation, packet, now);
}

fn finish_ring_pair(session: &CompanionSession, generation: u64) {
    ring_ack(
        session,
        generation,
        &ring_request(session, generation, 8),
        0,
        10,
    );
    let sync = ring_request(session, generation, 5);
    assert_ring_clock(&sync);
    ring_ack(session, generation, &sync, 0, 11);
    assert_ready(session, RING, generation);
}

fn assert_ring_clock(packet: &r1::R1Frame) {
    assert_eq!(packet.payload.len(), 12);
    assert_eq!(
        i16::from_le_bytes(packet.payload[0..2].try_into().unwrap()),
        5
    );
    assert_eq!(
        u32::from_le_bytes(packet.payload[2..6].try_into().unwrap()),
        UNIX_SEC
    );
}

fn begin_manual_ring_sync(session: &CompanionSession) -> (u64, r1::R1Frame) {
    let generation = attach(session, RING, "r1");
    finish_ring_pair(session, generation);
    session
        .perform_action(TIME_SYNC.into(), "{}".into())
        .unwrap();
    let request = ring_request(session, generation, 5);
    assert_ring_clock(&request);
    session.drain_events();
    session.tick(100).unwrap();
    (generation, request)
}

#[test]
fn ring_time_sync_requires_ack_from_matching_module_command_subcommand_and_serial() {
    let session = session();
    let (generation, request) = begin_manual_ring_sync(&session);
    for (module, command, subcommand, serial, status) in [
        (2, 0, 5, request.serial, 3),
        (1, 1, 5, request.serial, 3),
        (1, 0, 8, request.serial, 3),
        (1, 0, 5, request.serial.wrapping_add(1), 3),
        (1, 0, 5, request.serial, 0),
    ] {
        let packet =
            r1::encode_v2(module, command, subcommand, &[], serial, status, "firmware").unwrap();
        receive_ring(&session, generation, packet.clone(), 101);
        let events = session.drain_events();
        assert_eq!(events.len(), 1);
        assert_eq!(events[0].payload, packet);
        let ring = link(&session, RING);
        assert_eq!(ring.phase, LinkPhase::SyncingTime);
        assert!(ring.error.is_none());
        assert!(session.drain_effects().is_empty());
    }
    session.tick(10_099).unwrap();
    assert_eq!(link(&session, RING).phase, LinkPhase::SyncingTime);
    session.tick(10_100).unwrap();
    let ring = link(&session, RING);
    assert_eq!(ring.phase, LinkPhase::Failed);
    assert_eq!(
        ring.error.as_deref(),
        Some("Timed out waiting for device response")
    );
    assert_eq!(session.snapshot().error, ring.error);
}

#[test]
fn correlated_ring_time_rejection_surfaces_before_timeout() {
    let session = session();
    let (generation, request) = begin_manual_ring_sync(&session);
    ring_ack(&session, generation, &request, 1, 101);
    let ring = link(&session, RING);
    assert_eq!(ring.phase, LinkPhase::Failed);
    assert_eq!(
        ring.error.as_deref(),
        Some("R1 rejected command status 0x07")
    );
    assert_eq!(session.snapshot().error, ring.error);
    session.tick(10_100).unwrap();
    assert_eq!(link(&session, RING).error, ring.error);
}

#[test]
fn stale_subscription_failure_cannot_change_replacement_or_release_it() {
    let session = session();
    session.connect(LEFT, "old-peer".into()).unwrap();
    let old = take(&session, Some(LEFT), EffectKind::Connect).generation;
    start_subscription(&session, LEFT, old);

    session.disconnect(LEFT).unwrap();
    assert_eq!(
        take(&session, Some(LEFT), EffectKind::Disconnect).generation,
        old
    );
    session.connect(LEFT, "new-peer".into()).unwrap();
    let new = take(&session, Some(LEFT), EffectKind::Connect).generation;
    assert!(new > old);
    start_subscription(&session, LEFT, new);
    session
        .report_subscribed(LEFT, old, Some("late subscription failure".into()))
        .unwrap();
    assert_eq!(link(&session, LEFT).phase, LinkPhase::Subscribing);
    assert!(session.snapshot().error.is_none());
    assert!(session.drain_effects().is_empty());

    finish_subscription(&session, LEFT, new);
    let left = link(&session, LEFT);
    assert_eq!(
        (left.phase, left.generation, left.mtu),
        (LinkPhase::Ready, new, MTU)
    );
    assert_eq!(left.device_id, "new-peer");
}

#[test]
fn disconnect_during_connect_fences_late_completion() {
    let session = session();
    session.connect(RIGHT, "right-peer".into()).unwrap();
    let cancelled = take(&session, Some(RIGHT), EffectKind::Connect).generation;
    session.disconnect(RIGHT).unwrap();
    assert_eq!(
        take(&session, Some(RIGHT), EffectKind::Disconnect).generation,
        cancelled
    );

    session.report_connected(RIGHT, cancelled, MTU).unwrap();
    let right = link(&session, RIGHT);
    assert_eq!(right.phase, LinkPhase::Idle);
    assert!(right.generation > cancelled);
    assert!(!right.authenticated && !right.time_synced);
    assert!(session.device_settings().firmware_left.is_none());
    assert!(session.device_settings().firmware_right.is_none());
    assert!(session.drain_effects().is_empty());
}

fn assert_ready(session: &CompanionSession, role: DeviceRole, generation: u64) {
    let link = link(session, role);
    assert_eq!(
        (link.phase, link.generation, link.mtu),
        (LinkPhase::Ready, generation, MTU)
    );
    if role != LEFT {
        assert!(link.authenticated && link.time_synced);
    }
}

fn g2_write(effect: &TransportEffect, generation: u64, sid: u8) -> Vec<u8> {
    assert_eq!(
        (effect.role, effect.kind, effect.generation),
        (Some(RIGHT), EffectKind::Write, generation)
    );
    assert_eq!(effect.characteristic, G2_CONTROL_WRITE);
    let frame = g2::G2Reassembler::default()
        .feed(&effect.data, None)
        .unwrap();
    assert_eq!(frame.sid, sid);
    assert!(frame.crc_ok);
    frame.payload
}

fn receive_g2(
    session: &CompanionSession,
    role: DeviceRole,
    generation: u64,
    sid: u8,
    payload: &[u8],
    sequence: u8,
) {
    for bytes in g2::encode_frame(
        payload,
        sid,
        0,
        MTU.into(),
        sequence,
        g2::GLASSES_SOURCE,
        g2::GLASSES_DEST,
    ) {
        session
            .receive_notification(
                role,
                generation,
                G2_CONTROL_NOTIFY.into(),
                bytes,
                sequence.into(),
            )
            .unwrap();
    }
}

fn finish_right_setup(session: &CompanionSession, generation: u64) {
    for (sequence, sid, command, field) in [
        (1, 0x80, 4, 3),
        (2, 0x80, 5, 4),
        (3, 0x80, 128, 128),
        (4, 9, 2, 4),
    ] {
        let effect = take(session, Some(RIGHT), EffectKind::Write);
        let bytes = g2_write(&effect, generation, sid);
        let request = Reader::new(&bytes);
        assert_eq!(request.int(1), Some(command));
        let magic = request.int(2).unwrap();
        let inner = Reader::new(request.bytes(field).unwrap());
        let reply = match command {
            4 => {
                assert_eq!((inner.int(1), inner.int(2)), (Some(1), Some(4)));
                services::devcfg_auth(magic, true, 4, 0)
            }
            5 => {
                assert_eq!(inner.int(1), Some(1));
                services::devcfg_role_change(magic, 1, 0)
            }
            128 => {
                assert_eq!(
                    (inner.int(1), inner.int(2)),
                    (Some(UNIX_SEC.into()), Some(22))
                );
                services::devcfg_time_sync(magic, UNIX_SEC.into(), 22, 0)
            }
            2 => services::g2setting_report(
                magic,
                &json!({
                    "settingInfoType": 1, "autoBrightnessLevel": 60,
                    "wearDetectionSwitchRestored": true, "silentModeSwitchRestored": false,
                    "battery": 82, "leftSoftwareVersion": "2.5.0.14"
                }),
            ),
            _ => unreachable!(),
        };
        complete_write(session, &effect);
        receive_g2(session, RIGHT, generation, sid, &reply, sequence);
    }
    assert_ready(session, RIGHT, generation);
}

#[test]
fn scanned_roles_complete_setup_and_interleaved_setting_and_ring_requests() {
    let session = session();
    let peers = [
        (RIGHT, "right-peer"),
        (LEFT, "left-peer"),
        (RING, "ring-peer"),
    ];
    session.start_scan().unwrap();
    take(&session, None, EffectKind::StartScan);
    for (role, id) in peers {
        session
            .report_discovered(role, id.into(), id.into(), -55)
            .unwrap();
    }
    assert!(session.snapshot().scanning);
    session.stop_scan().unwrap();
    take(&session, None, EffectKind::StopScan);
    let scanned = session.snapshot().devices;
    assert_eq!(
        scanned
            .iter()
            .map(|peer| (peer.role, peer.device_id.as_str()))
            .collect::<Vec<_>>(),
        peers
    );

    for peer in &scanned {
        session.connect(peer.role, peer.device_id.clone()).unwrap();
    }
    let connections = session.drain_effects();
    assert_eq!(connections.len(), peers.len());
    for (effect, (role, id)) in connections.iter().zip(peers) {
        assert_eq!(
            (effect.kind, effect.role, effect.device_id.as_str()),
            (EffectKind::Connect, Some(role), id)
        );
        assert_eq!(link(&session, role).phase, LinkPhase::Connecting);
        assert_eq!(effect.generation, 1);
    }
    let left = connections[1].generation;
    start_subscription(&session, LEFT, left);
    finish_subscription(&session, LEFT, left);
    assert_ready(&session, LEFT, left);
    let right = connections[0].generation;
    start_subscription(&session, RIGHT, right);
    finish_subscription(&session, RIGHT, right);
    finish_right_setup(&session, right);
    let ring = connections[2].generation;
    start_subscription(&session, RING, ring);
    finish_subscription(&session, RING, ring);
    assert_eq!(link(&session, RING).bond_state, BondState::Skipped);
    finish_ring_pair(&session, ring);
    let before = session.device_settings();
    assert_eq!(
        (
            before.brightness,
            before.wear_detection,
            before.silent_mode,
            before.battery
        ),
        (Some(60), Some(true), Some(false), Some(82))
    );
    assert_eq!(before.firmware_left.as_deref(), Some("2.5.0.14"));

    for (action, payload) in [
        (BRIGHTNESS, r#"{"level":80}"#),
        ("action.settings.g2-set-silent-mode", r#"{"enabled":true}"#),
        (
            "action.settings.g2-set-wear-detection",
            r#"{"enabled":false}"#,
        ),
    ] {
        session
            .enqueue_action(action.into(), payload.into())
            .unwrap();
    }
    session
        .perform_action(TIME_SYNC.into(), "{}".into())
        .unwrap();
    let mut writes = session.drain_effects().into_iter();
    let mut setting = writes.next().unwrap();
    let time_request = decode_ring_write(&session, writes.next().unwrap(), ring, 5);
    assert!(writes.next().is_none());
    assert_ring_clock(&time_request);
    for (sequence, field, value_field, expected) in [(20, 1, 2, 80), (21, 6, 1, 1), (22, 5, 1, 0)] {
        let bytes = g2_write(&setting, right, 9);
        let request = Reader::new(&bytes);
        assert_eq!(request.int(1), Some(1));
        let info = Reader::new(request.bytes(3).unwrap());
        assert_eq!(
            Reader::new(info.bytes(field).unwrap()).int(value_field),
            Some(expected)
        );
        assert!(session.device_settings().pending);
        complete_write(&session, &setting);
        if sequence == 20 {
            assert_eq!(link(&session, RING).phase, LinkPhase::SyncingTime);
            ring_ack(&session, ring, &time_request, 0, 20);
        }
        let ack = services::g2setting_respond(252, request.int(2).unwrap(), 0);
        receive_g2(&session, RIGHT, right, 9, &ack, sequence);
        if sequence < 22 {
            setting = take(&session, Some(RIGHT), EffectKind::Write);
        }
    }
    assert_ready(&session, RING, ring);
    let after = session.device_settings();
    assert_eq!(
        (after.brightness, after.wear_detection, after.silent_mode),
        (Some(80), Some(false), Some(true))
    );
    assert!(!after.pending && after.last_ack.unwrap().ok);
    assert!(session.snapshot().error.is_none());
    assert_eq!(before.brightness, Some(60));

    session
        .perform_action("action.dashboard.g2-send-time-sync".into(), "{}".into())
        .unwrap();
    let write = take(&session, Some(RIGHT), EffectKind::Write);
    let payload = g2_write(&write, right, 0x80);
    let sync = Reader::new(&payload);
    assert_eq!(sync.int(1), Some(128));
    let clock = Reader::new(sync.bytes(128).unwrap());
    assert_eq!(
        (clock.int(1), clock.int(2)),
        (Some(UNIX_SEC.into()), Some(22))
    );
    assert!(!link(&session, RIGHT).time_synced);
    complete_write(&session, &write);
    let reply = services::devcfg_time_sync(sync.int(2).unwrap(), UNIX_SEC.into(), 22, 0);
    receive_g2(&session, RIGHT, right, 0x80, &reply, 23);
    assert_ready(&session, RIGHT, right);
    assert!(session.drain_effects().is_empty());

    session.disconnect(RING).unwrap();
    assert_eq!(
        take(&session, Some(RING), EffectKind::Disconnect).generation,
        ring
    );
    assert_eq!(link(&session, RING).phase, LinkPhase::Idle);
    assert_ready(&session, RIGHT, right);
    assert_ready(&session, LEFT, left);
    assert_eq!(session.device_settings().brightness, Some(80));
    session.disconnect(RIGHT).unwrap();
    assert_eq!(
        take(&session, Some(RIGHT), EffectKind::Disconnect).generation,
        right
    );
    assert_eq!(link(&session, RIGHT).phase, LinkPhase::Idle);
    assert_ready(&session, LEFT, left);
    let last = session.device_settings();
    assert_eq!(
        (last.brightness, last.silent_mode, last.wear_detection),
        (Some(80), Some(true), Some(false))
    );
    assert!(!last.pending);
}

#[test]
fn left_reports_arrive_as_left_events_without_changing_right_authentication() {
    let session = session();
    let left = attach(&session, LEFT, "left-peer");
    let right = attach(&session, RIGHT, "right-peer");
    finish_right_setup(&session, right);
    session.drain_events();

    let denial = services::devcfg_auth(222, true, 4, 9);
    let heartbeat = services::devcfg_heartbeat_report(77, UNIX_SEC.into(), 55, 50);
    let settings = services::g2setting_report(
        5,
        &json!({"settingInfoType":1,"autoBrightnessLevel":42,"silentModeSwitchRestored":true,"wearDetectionSwitchRestored":true,"battery":33,"leftSoftwareVersion":"9.9.9","rightSoftwareVersion":"8.8.8"}),
    );
    for (seq, sid, packet) in [(30, 0x80, denial), (31, 0x80, heartbeat), (32, 9, settings)] {
        receive_g2(&session, LEFT, left, sid, &packet, seq);
        let events = session.drain_events();
        assert_eq!(events.len(), 1);
        let event = &events[0];
        assert_eq!(
            (event.role, event.generation, event.service),
            (LEFT, left, Some(sid))
        );
        assert_eq!(event.payload, packet);
        assert_ready(&session, RIGHT, right);
        assert_ready(&session, LEFT, left);
        assert!(session.snapshot().error.is_none());
        if seq == 31 {
            assert_eq!(session.device_settings().battery, Some(55));
        }
        if seq == 32 {
            let view = session.device_settings();
            assert_eq!(
                (
                    view.brightness,
                    view.silent_mode,
                    view.wear_detection,
                    view.battery
                ),
                (Some(42), Some(true), Some(true), Some(33))
            );
            assert_eq!(
                (
                    view.firmware_left.as_deref(),
                    view.firmware_right.as_deref()
                ),
                (Some("9.9.9"), Some("8.8.8"))
            );
            assert!(view.last_ack.is_none());
        }
        assert!(session.drain_effects().is_empty());
    }
    let logs = session.session_diagnostics();
    for label in ["G2_AUTH_RX", "G2_HEARTBEAT_REPORT_RX", "G2_CFG_REPORT_RX"] {
        assert!(
            logs.iter()
                .any(|entry| entry.role == LEFT && entry.label == label)
        );
    }
}

#[test]
fn left_reports_and_acknowledgements_cannot_settle_right_setting_request() {
    let s = session();
    let left = attach(&s, LEFT, "left-peer");
    let right = attach(&s, RIGHT, "right-peer");
    finish_right_setup(&s, right);
    s.perform_action(BRIGHTNESS.into(), r#"{"level":80}"#.into())
        .unwrap();
    let effect = take(&s, Some(RIGHT), EffectKind::Write);
    let request = g2_write(&effect, right, 9);
    let magic = Reader::new(&request).int(2).unwrap();
    complete_write(&s, &effect);
    let report = services::g2setting_report(
        magic,
        &json!({"settingInfoType":1,"autoBrightnessLevel":42}),
    );
    receive_g2(&s, LEFT, left, 9, &report, 30);
    assert_eq!(s.device_settings().brightness, Some(42));
    assert!(s.device_settings().pending);
    for result in [0, 7] {
        let ack = services::g2setting_respond(252, magic, result);
        receive_g2(&s, LEFT, left, 9, &ack, 31 + result as u8);
        assert!(s.device_settings().pending);
        assert!(s.device_settings().last_ack.is_none());
        assert!(s.snapshot().error.is_none());
    }
    let ack = services::g2setting_respond(252, magic, 0);
    receive_g2(&s, RIGHT, right, 9, &ack, 40);
    assert!(!s.device_settings().pending);
    assert!(s.device_settings().last_ack.unwrap().ok);
}

#[test]
fn raw_write_failure_is_scoped_to_that_effect_and_later_write_succeeds() {
    let s = session();
    let generation = attach(&s, RIGHT, "right-peer");
    finish_right_setup(&s, generation);
    let first = s
        .send_cancellable_raw(RIGHT, G2_CONTROL_WRITE.into(), vec![1, 2], true)
        .unwrap();
    let effect = take(&s, Some(RIGHT), EffectKind::Write);
    assert_eq!(effect.effect_id, first);
    assert!(s.mark_raw_effect_submitted(first, generation));
    s.report_effect_result(first, generation, Some("GATT write rejected".into()))
        .unwrap();
    assert_ready(&s, RIGHT, generation);
    assert!(s.snapshot().error.is_none());
    assert!(s.drain_effects().is_empty());
    let next = s
        .send_cancellable_raw(RIGHT, G2_CONTROL_WRITE.into(), vec![3], true)
        .unwrap();
    let effect = take(&s, Some(RIGHT), EffectKind::Write);
    assert_eq!(effect.effect_id, next);
    assert!(s.mark_raw_effect_submitted(next, generation));
    s.report_effect_result(next, generation, None).unwrap();
    assert_ready(&s, RIGHT, generation);
}

#[test]
fn ring_pairing_proceeds_after_bond_success_failure_or_unsupported_capability() {
    for (supported, detail, expected) in [
        (true, None, BondState::Bonded),
        (true, Some("Bond timed out"), BondState::Failed),
        (false, None, BondState::Skipped),
    ] {
        let session = session();
        session.set_bond_supported(supported).unwrap();
        let generation = attach(&session, RING, "verified-ring");
        if supported {
            let effect = take(&session, Some(RING), EffectKind::Bond);
            assert_eq!(
                (effect.generation, effect.device_id.as_str()),
                (generation, "verified-ring")
            );
            assert_eq!(link(&session, RING).phase, LinkPhase::Bonding);
            session
                .report_bonded(RING, generation, detail.map(str::to_owned))
                .unwrap();
        }
        finish_ring_pair(&session, generation);
        let ring = link(&session, RING);
        assert_eq!(ring.bond_state, expected);
        assert_eq!(ring.bond_detail.as_deref(), detail);
    }
}

#[test]
fn initial_subscription_failure_releases_only_the_failed_generation_then_allows_retry() {
    let session = session();
    session.connect(LEFT, "left-peer".into()).unwrap();
    let first = take(&session, Some(LEFT), EffectKind::Connect).generation;
    start_subscription(&session, LEFT, first);
    session
        .report_subscribed(LEFT, first, Some("subscription failed".into()))
        .unwrap();
    let release = take(&session, Some(LEFT), EffectKind::Disconnect);
    assert_eq!(
        (release.generation, release.device_id.as_str()),
        (first, "left-peer")
    );
    assert_eq!(link(&session, LEFT).phase, LinkPhase::Failed);
    assert_eq!(
        session.snapshot().error.as_deref(),
        Some("subscription failed")
    );

    session.report_disconnected(LEFT, first, None).unwrap();
    session.retry(LEFT).unwrap();
    let second = take(&session, Some(LEFT), EffectKind::Connect).generation;
    assert!(second > first);
    start_subscription(&session, LEFT, second);
    finish_subscription(&session, LEFT, second);
    assert_ready(&session, LEFT, second);
    assert!(session.snapshot().error.is_none());
    session.disconnect(LEFT).unwrap();
    assert_eq!(
        take(&session, Some(LEFT), EffectKind::Disconnect).generation,
        second
    );
    assert_eq!(link(&session, LEFT).phase, LinkPhase::Idle);
}

#[test]
fn setting_action_without_ready_link_cannot_open_a_transport() {
    let session = session();
    let result = session.perform_action(BRIGHTNESS.into(), r#"{"level":80}"#.into());
    assert!(
        matches!(result, Err(SdkError::InvalidState { .. })),
        "{result:?}"
    );
    assert_eq!(link(&session, RIGHT).phase, LinkPhase::Idle);
    assert!(!session.device_settings().pending);
    assert!(session.drain_effects().is_empty());
}

#[test]
fn public_session_diagnostics_keep_recent_entries_and_omit_transport_error_text() {
    let session = session();
    let generation = attach(&session, RING, "ring-peer");
    finish_ring_pair(&session, generation);
    assert_eq!(
        session.session_diagnostics().first().unwrap().label,
        "R1_PAIR_AUTH_TX"
    );
    for now in 20..85 {
        session
            .perform_action(TIME_SYNC.into(), "{}".into())
            .unwrap();
        let request = ring_request(&session, generation, 5);
        ring_ack(&session, generation, &request, 0, now);
    }

    session
        .perform_action(TIME_SYNC.into(), "{}".into())
        .unwrap();
    let write = take(&session, Some(RING), EffectKind::Write);
    let detail = "write failed: token=fixture-only-secret";
    session
        .report_effect_result(write.effect_id, generation, Some(detail.into()))
        .unwrap();
    assert_eq!(link(&session, RING).phase, LinkPhase::Failed);

    let diagnostics = session.session_diagnostics();
    assert_eq!(diagnostics.len(), 128);
    assert_eq!(diagnostics.first().unwrap().label, "R1_TIME_SYNC_RX");
    assert_eq!(diagnostics.last().unwrap().label, "R1_TIME_SYNC_TX");
    assert!(diagnostics.iter().all(|entry| entry.role == RING
        && entry.generation == generation
        && entry.hex == "[redacted]"
        && entry.byte_count > 0));
    assert!(!format!("{diagnostics:?}").contains("fixture-only-secret"));
}
