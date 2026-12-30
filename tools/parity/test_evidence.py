import copy
import unittest

from catalog import Catalog, plan_for
from evidence import Window, decode_wire
from timing import check_window

R1_APP = "00f9f1e725640164030000000e0c002dbb"
R1_FIRMWARE = "00f532c6bf640164030000000e0c002dbb"
R1_CORRUPT = "00f532c6be640164030000000e0c002dbb"
G2_PART_ONE = "aa00070302018000080410"
G2_PART_TWO = "aa000707020280002a1a020801583e"
G2_ANSWER = "aa000708010180000804102a1a004c3c"
G2_WRONG_MAGIC = "aa00070a01018000080410291a0208018ad0"


def wire(seq, payload, *, peer="r1", characteristic="BAE80012", kind="wire_in"):
    return dict(seq=seq, kind=kind, data=dict(peer=peer, characteristic=characteristic, hex=payload))


def capture(**fields):
    return {**{
        "marker": {"seq": 10, "commandIndex": 3, "frame": 2},
        "events": [], "commands": [], "snapshot": {}, "ui": {},
        "started_ms": 9000, "first_proof_ms": 9500, "ended_ms": 17000,
    }, **fields}


class EvidenceTest(unittest.TestCase):
    def test_decodes_both_r1_v2_variants_and_rejects_corrupt_checksum(self):
        app, firmware, corrupt = decode_wire([wire(42, raw) for raw in (R1_APP, R1_FIRMWARE, R1_CORRUPT)])
        for frame, variant in ((app, "app"), (firmware, "firmware")):
            self.assertEqual({k: frame[k] for k in ("seq", "kind", "module", "cmd", "sub", "variant")},
                             {"seq": 42, "kind": "r1", "module": 1, "cmd": 0, "sub": 14, "variant": variant})
        self.assertEqual((corrupt["kind"], corrupt["error"]), ("undecoded", "R1 CRC-32 mismatch"))

    def test_reply_before_r1_write_cannot_prove_completion(self):
        answer = wire(11, R1_FIRMWARE, characteristic="BAE80013", kind="wire_out")
        request = wire(12, R1_APP)
        expect = {"r1": [1, 0, 14]}
        self.assertIsNone(Window(capture(events=[answer, request]), []).check(expect))
        answer["seq"] = 13
        self.assertEqual(Window(capture(events=[request, answer]), []).check(expect),
                         "wire_in r1/BAE80012#12 answered by wire_out r1/BAE80013#13")

    def test_g2_fragments_require_checksum_marker_and_matching_answer(self):
        events = [
            wire(11, G2_PART_ONE, peer="g2_r", characteristic="5401"),
            wire(12, G2_PART_TWO, peer="g2_r", characteristic="5401"),
            wire(13, G2_WRONG_MAGIC, peer="g2_r", characteristic="5402", kind="wire_out"),
            wire(14, G2_ANSWER, peer="g2_r", characteristic="5402", kind="wire_out"),
        ]
        expect = {"g2": 128, "command": 4, "path": [3, 1], "equals": 1, "answered": True}
        data = capture(events=events)
        self.assertEqual(Window(data, []).check(expect), "wire_in g2_r/5401#12 answered by wire_out g2_r/5402#14")
        wrong_magic = copy.deepcopy(data)
        wrong_magic["events"].pop()
        self.assertIsNone(Window(wrong_magic, []).check(expect))
        before_marker = copy.deepcopy(data)
        before_marker["marker"]["seq"] = 11
        self.assertIsNone(Window(before_marker, []).check(expect))
        corrupt = copy.deepcopy(data)
        corrupt["events"][1]["data"]["hex"] = G2_PART_TWO[:-2] + "ff"
        self.assertIsNone(Window(corrupt, []).check(expect))

    def test_post_marker_commands_and_latest_scan_state(self):
        events = [
            {"index": 3, "type": "subscribe", "peer": "g2_r", "enable": True},
            {"index": 4, "type": "subscribe", "peer": "g2_r", "enable": False},
            {"index": 5, "type": "scan_stop"},
            {"index": 6, "type": "scan_start"},
        ]
        window = Window(capture(commands=events), [])
        self.assertIsNone(window.check({"bridge": "subscribe", "peer": "g2_r"}))
        self.assertIsNone(window.check({"scanStopped": True}))
        self.assertIsNone(window.check({"quiet": True}))
        self.assertEqual(Window(capture(commands=events[:-1]), []).check({"scanStopped": True}),
                         "bridge latest scan command is scan_stop")

    def test_quiet_cannot_pass_with_incomplete_wire_traffic(self):
        event = wire(12, G2_PART_ONE, peer="g2_r", characteristic="5401")
        self.assertIsNone(Window(capture(events=[event]), []).check({"quiet": True}))

    def test_literal_raw_write_can_prove_an_intentionally_unframed_action(self):
        data = capture(events=[wire(11, "0102030405060708", peer="g2_r", characteristic="5401")])
        expect = {"raw": "0102030405060708", "peer": "g2_r", "characteristic": "5401"}
        self.assertEqual(Window(data, []).check(expect),
                         "wire_in g2_r/5401#11 hex=0102030405060708")

    def test_missing_ui_observation_does_not_prove_absence(self):
        expect = {"ui": "permissions", "absent": True}
        self.assertIsNone(Window(capture(), []).check(expect))
        self.assertEqual(Window(capture(ui={"permissions": {"text": None}}), []).check(expect),
                         "ui permissions absent")

    def test_post_tap_firmware_refusal_can_overturn_positive_evidence(self):
        command = {"index": 4, "type": "scan_start"}
        events = [
            {"seq": 10, "kind": "uart1", "device": "g2", "data": {"line": "old handler failed"}},
            {"seq": 11, "kind": "uart1", "device": "g2", "data": {"line": "LVGL details"}},
            {"seq": 12, "kind": "uart1", "device": "g2", "data": {"line": "\x1b[31mhandler failed\x1b[0m"}},
            {"seq": 13, "kind": "uart1", "device": "g2",
             "data": {"line": "lv_draw_buf_init: Data is not aligned, ignored"}},
        ]
        window = Window(capture(events=events, commands=[command]), [])
        plan = {"expect": [{"bridge": "scan_start"}]}
        result = window.evaluate(plan)
        self.assertEqual(result["missing"], [])
        self.assertEqual(result["firmware_rejects"], ["handler failed"])
        self.assertEqual(result["errors"], ["Unexpected firmware rejection"])
        self.assertEqual(window.evaluate({**plan, "rejects": {"regex": "handler failed", "flags": ""}})["errors"], [])
        self.assertEqual(window.evaluate({**plan, "rejects": "unsupported command"})["errors"],
                         ["Unexpected firmware rejection", "Expected firmware rejection was absent"])

    def test_quiet_window_and_firmware_settle_both_use_device_time(self):
        catalog = Catalog()
        plan = plan_for(catalog.entries["action-devices-refresh-system-state"], "android")
        self.assertIsNone(check_window(plan, capture()))
        self.assertIn("window closed", check_window(plan, capture(ended_ms=16999)))
        self.assertIn("settle interval", check_window(plan, capture(first_proof_ms=16001)))
        raw = {"expect": [{"g2": 128}, {"quiet": True}], "timeoutMs": 8000}
        self.assertIn("45000 ms window", check_window(raw, capture()))

    def test_snapshot_state_and_fresh_lit_frame(self):
        g2 = {"auth": True, "frame_seq": 3, "display_on": True,
              "executor": {"capture": {"frame": {"nonzero_bytes": 2}}}}
        data = capture(snapshot={"g2": g2})
        window = Window(data, [])
        self.assertEqual(window.check({"state": "g2.auth", "equals": True}), "snapshot g2.auth=True")
        self.assertIsNone(window.check({"state": "g2.auth", "equals": 1}))
        self.assertEqual(window.check({"drew": True}), "lens frame 3 after 2")
        g2["frame_seq"] = 2
        self.assertIsNone(Window(data, []).check({"drew": True}))


if __name__ == "__main__":
    unittest.main()
