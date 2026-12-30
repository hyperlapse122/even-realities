use even_sdk::r1_dfu::{
    R1DfuEntry, R1DfuEntryEffect, R1DfuEntryEffectKind as Effect, R1DfuEntryOutcome as Outcome,
    R1DfuEntryPhase,
};

const NOW: u64 = 100;
const BUTTONLESS: &str = "8ec90003-f315-4f60-9fb8-838830daea50";

fn pending(entry: &R1DfuEntry, kind: Effect) -> R1DfuEntryEffect {
    let effect = entry.effect(NOW).unwrap().unwrap();
    assert_eq!(effect.kind, kind);
    effect
}

fn succeeds(entry: &R1DfuEntry, effect: &R1DfuEntryEffect) {
    assert!(
        entry
            .complete(
                effect.ticket,
                effect.generation,
                Outcome::Succeeded,
                None,
                None,
                NOW,
            )
            .unwrap()
    );
}

#[test]
fn entry_waits_for_indications_before_sending_enter_bootloader() {
    let entry = R1DfuEntry::new("ring".into(), NOW).unwrap();
    let release = pending(&entry, Effect::DisconnectSession);
    succeeds(&entry, &release);
    let probe = pending(&entry, Effect::ConnectButtonless);
    succeeds(&entry, &probe);

    let subscribe = pending(&entry, Effect::SubscribeButtonless);
    assert_eq!(subscribe.characteristic.as_deref(), Some(BUTTONLESS));
    assert_eq!(subscribe.generation, probe.generation);
    assert!(subscribe.data.is_empty());
    // A duplicate result from the probe cannot substitute for the subscription.
    assert!(
        !entry
            .complete(
                probe.ticket,
                probe.generation,
                Outcome::Succeeded,
                None,
                None,
                NOW,
            )
            .unwrap()
    );
    assert_eq!(
        pending(&entry, Effect::SubscribeButtonless).ticket,
        subscribe.ticket
    );
    succeeds(&entry, &subscribe);

    let enter = pending(&entry, Effect::EnterButtonless);
    assert_eq!(enter.characteristic, subscribe.characteristic);
    assert_eq!(enter.generation, subscribe.generation);
    assert_eq!(enter.data, [1]);
    assert!(enter.with_response);
    assert_eq!(entry.drain_events().unwrap()[0].label, "R1_DFU_BUTTONLESS");
}

#[test]
fn entry_stops_after_probe_or_indication_failure() {
    for (failure, detail) in [
        (Effect::ConnectButtonless, "BLE connect timed out"),
        (Effect::SubscribeButtonless, "characteristic not available"),
    ] {
        let entry = R1DfuEntry::new("ring".into(), NOW).unwrap();
        succeeds(&entry, &pending(&entry, Effect::DisconnectSession));
        if failure == Effect::SubscribeButtonless {
            succeeds(&entry, &pending(&entry, Effect::ConnectButtonless));
        }
        let effect = pending(&entry, failure);
        assert!(
            entry
                .complete(
                    effect.ticket,
                    effect.generation,
                    Outcome::Failed,
                    None,
                    Some(detail.into()),
                    NOW,
                )
                .unwrap()
        );
        let state = entry.progress().unwrap();
        assert_eq!(state.phase, R1DfuEntryPhase::Failed);
        assert_eq!(state.error.as_deref(), Some(detail));
        assert!(entry.effect(effect.deadline_ms).unwrap().is_none());
        assert!(entry.drain_events().unwrap().is_empty());
    }
}
