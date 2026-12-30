// Captured from the pinned EvenHubTest with the original static methods.
// Each record stores the arguments and return value, excluding nested helper calls.
use even_protocol::{
    g2::{hub, services::*},
    util::{bytes_to_hex, hex_to_bytes},
};
use serde_json::{Value, json};

#[test]
fn original_evenhub_packets_and_events() {
    let vectors: Vec<Value> = serde_json::from_str(include_str!("fixtures/hub.json")).unwrap();
    assert_eq!(vectors.len(), 43);
    let mut failures = 0;
    for (index, v) in vectors.iter().enumerate() {
        let a = &v["args"];
        let int = |i: usize| a[i].as_i64().unwrap();
        let text = |i: usize| a[i].as_str().unwrap();
        let bytes = |i: usize| hex_to_bytes(text(i)).unwrap();
        let method = v["method"].as_str().unwrap();
        let actual = if method == "parse" {
            hub::event(&bytes(0))
        } else {
            let encoded = match method {
                "createPage" => evenhub_create_page(text(0), text(1), int(2), 0, PAGE_WIDGET_ID),
                "textUpdate" => hub::replace_text(text(0), int(1), 2, "body").unwrap(),
                "shutdown" => evenhub_shutdown(int(0), int(1)),
                "audioCtr" => evenhub_audio_ctr(a[0].as_bool().unwrap(), int(1)),
                "imuCtrl" => evenhub_imu_ctrl(a[0].as_bool().unwrap(), int(1), int(2)),
                "menuSubItemSwitchResponse" => {
                    evenhub_menu_subitem_switch_response(int(0), int(1), int(2), int(3))
                }
                "heartbeat" => evenhub_heartbeat(int(0), int(1)),
                "textUpdateWithOffset" => evenhub_text_update(
                    text(0),
                    int(1),
                    int(2),
                    text(3),
                    int(4),
                    Some(int(5)),
                    Some(int(6)),
                ),
                "menuStartupResponse" => evenhub_menu_startup_response(int(0), int(1), text(2)),
                "wrapperRaw" => evenhub_package(
                    int(0),
                    int(1),
                    a[2].as_u64().map(|v| v as u32),
                    a[3].as_str().map(|_| bytes(3)).as_deref(),
                ),
                "createImagePage" => {
                    evenhub_create_image_page(text(0), &a[1], int(2), int(3), int(4)).unwrap()
                }
                "rebuildImagePage" => hub::rebuild_image_page(text(0), &a[1], int(2)).unwrap(),
                "createMenuPage" => {
                    evenhub_create_menu_page(text(0), &a[1], int(2), int(3), int(4))
                }
                "imageRawData" => evenhub_image_raw_data(
                    int(0),
                    int(1),
                    text(2),
                    int(3),
                    int(4),
                    int(5),
                    int(6),
                    int(7),
                    &bytes(8),
                ),
                _ => panic!("{method}"),
            };
            json!(bytes_to_hex(&encoded))
        };
        if actual != v["result"] {
            eprintln!(
                "case {index} {method} got {actual} expected {}",
                v["result"]
            );
            failures += 1;
        }
        let label = match index {
            _ if actual["sysEvent"]["eventType"] == 3 => Some("Input: Double tap (Ring touch)"),
            _ if actual["sysEvent"]["eventType"] == 8 => Some("Input: IMU data (Glasses touch)"),
            _ if !actual["textEvent"].is_null() => Some("Input: text 'body' event=4"),
            _ if !actual["listEvent"].is_null() => {
                Some("Input: list 'menu' selected=item4 idx=4 event=0")
            }
            _ => None,
        };
        assert_eq!(hub::describe_input(&actual).as_deref(), label);
    }
    assert_eq!(failures, 0);
    assert_eq!(evenhub_success_code(10), 8);
}
#[test]
fn image_container_count_restricted_before_encoding() {
    for n in [0, 5] {
        let images = json!(vec![json!({}); n]);
        assert!(evenhub_create_image_page("bad", &images, 10000, 0, 0).is_err());
        assert!(hub::rebuild_image_page("bad", &images, 0).is_err());
    }
}
