//! Local GoMore key vectors from the original protocol package.
use even_sdk::gomore::{go_more_local_key, go_more_local_key_for_device};

#[test]
fn source_local_keys_prefer_a_trimmed_uuid_then_serial_then_offline_seed() {
    let key = go_more_local_key("uuid-a".into());
    assert_eq!(
        key,
        "0660c577829a840ebb471a3ed2c0644bc89ee3c5e23af17f30911f0958125f71"
    );
    assert_eq!(key, go_more_local_key("uuid-a".into()));
    assert_ne!(key, go_more_local_key("uuid-b".into()));
    assert!(key.len() == 64 && key.bytes().all(|b| matches!(b, b'0'..=b'9' | b'a'..=b'f')));
    assert_eq!(
        go_more_local_key_for_device(
            Some("  ring-uuid-7F3A  ".into()),
            Some("serial-ignored".into())
        ),
        "eacf418eaaba64ec3f1f1c434ad11b54e2f45c081275f7fcbfc9a96fbf560704"
    );
    assert_eq!(
        go_more_local_key_for_device(Some(" ".into()), Some("serial-1".into())),
        go_more_local_key("serial-1".into())
    );
    assert_eq!(
        go_more_local_key_for_device(None, None),
        go_more_local_key("offline-r1".into())
    );
    assert_eq!(
        go_more_local_key("  ".into()),
        go_more_local_key("local-ring".into())
    );
    assert_eq!(
        even_protocol::bytes::sha256_hex(b"abc"),
        "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    );
}
