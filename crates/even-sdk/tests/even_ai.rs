//! Expected fields from the baseline EvenAiProto parser. Absent optional values
//! are omitted in the public JSON representation.
use even_protocol::util::hex_to_bytes;
use even_sdk::even_ai::decode_even_ai_packet;
use serde_json::Value;

fn compare(expected: &Value, actual: &Value, path: &str, failures: &mut Vec<String>) {
    match expected {
        Value::Object(values) => {
            for (key, value) in values {
                compare(value, &actual[key], &format!("{path}.{key}"), failures);
            }
        }
        _ if expected != actual => failures.push(format!("{path}: {actual} expected {expected}")),
        _ => (),
    }
}
#[test]
fn baseline_packets_decode_through_public_api() {
    let cases: Vec<Value> = serde_json::from_str(include_str!("fixtures/even_ai.json")).unwrap();
    assert_eq!(cases.len(), 25);
    let mut failures = Vec::new();
    for case in cases {
        let raw = hex_to_bytes(case["payload"].as_str().unwrap()).unwrap();
        let packet: Value = serde_json::from_str(&decode_even_ai_packet(raw).unwrap()).unwrap();
        compare(
            &case["decoded"],
            &packet,
            case["name"].as_str().unwrap(),
            &mut failures,
        );
    }
    assert!(failures.is_empty(), "{}", failures.join("\n"));
}
