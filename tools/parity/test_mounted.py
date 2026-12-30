"""The mounted application's evidence is independent of the UI and contains no wire bodies."""
from copy import deepcopy
import json
import unittest
from unittest.mock import patch

from mounted import control, error_category, page_ack, summarize, wait_for_signout


def evidence():
    events = [
        {"kind": direction, "data": {"peer": peer, "characteristic": channel, "length": 2, "hex": "a1b2"}}
        for peer, channels in (("g2_r", ("5401", "5402")), ("g2_l", ("5401", "5402")),
                               ("r1", ("BAE80012", "BAE80013")))
        for direction, channel in zip(("wire_in", "wire_out"), channels)
    ]
    return {"status": {"backend": "renode", "executes_firmware": True},
            "snapshot": {"g2": {"auth": True}}, "events": events}


class MountedEvidenceTest(unittest.TestCase):
    def test_page_reply_must_follow_the_request_and_match_peer_id_and_result(self):
        request = {"payload": bytes.fromhex("08 00 10 25 1a 00"), "seq": 50}
        reply = dict(seq=51, peer="g2_r", service=224, kind="g2",
                     payload=bytes.fromhex("08 01 10 25 22 00"))
        self.assertEqual(page_ack(request, [reply]), 51)
        self.assertIsNone(page_ack(request, [dict(reply, seq=49), dict(reply, peer="g2_l"),
                                             dict(reply, payload=bytes.fromhex("08 01 10 26 22 00"))]))
        for invalid in ("08 01 10 25 22 02 08 01", "08 01 10 25", "08 02 10 25 22 00"):
            with self.assertRaises(ValueError):
                page_ack(request, [dict(reply, payload=bytes.fromhex(invalid))])

    def test_text_written_into_a_mounted_page_has_its_own_reply(self):
        request = {"payload": bytes.fromhex("08 05 10 25 4a 00"), "seq": 50}
        reply = dict(seq=51, peer="g2_r", service=224, kind="g2",
                     payload=bytes.fromhex("08 06 10 25 52 02 08 08"))
        self.assertEqual(page_ack(request, [reply], updates=True), 51)
        with self.assertRaises(ValueError):
            page_ack(request, [dict(reply, payload=bytes.fromhex("08 01 10 25 22 00"))], updates=True)

    def test_text_refused_before_the_page_exists_is_no_answer(self):
        request = {"payload": bytes.fromhex("08 05 10 25 4a 00"), "seq": 50}
        refused = dict(seq=51, peer="g2_r", service=224, kind="g2",
                       payload=bytes.fromhex("08 06 10 25 52 02 08 09"))
        self.assertIsNone(page_ack(request, [refused], updates=True))

    def test_status_uses_fixed_categories_only(self):
        for detail, expected in [(None, None), ("token=private", "other"),
                                 ("another request is pending: private", "busy")]:
            self.assertEqual(error_category(lambda *_: {"text": detail}), expected)

    @patch("mounted.time.sleep")
    @patch("mounted.control")
    def test_idle_waits_for_bridge_logout(self, read, pause):
        read.side_effect = [{"g2": {"auth": True}}, {"g2": {"auth": False}}]
        wait_for_signout({})
        self.assertEqual(read.call_count, 2)
        pause.assert_called_once()

    @patch("mounted.control")
    def test_missing_logout_is_not_success(self, read):
        for auth in (True, None, 0):
            read.return_value = {"g2": {"auth": auth}}
            with self.assertRaisesRegex(TimeoutError, "retained authentication"):
                wait_for_signout({}, timeout=0)

    def test_only_counts_and_readiness_survive(self):
        report = summarize(evidence())
        self.assertEqual(list(report["frames"].values()), [1] * 6)
        self.assertNotIn("a1b2", json.dumps(report))
        self.assertEqual(report["ready"], ["G2_RIGHT", "G2_LEFT", "R1"])

    def test_every_direction_and_peer_is_required(self):
        data = evidence()
        for index in range(6):
            with self.subTest(index=index):
                changed = deepcopy(data)
                changed["events"].pop(index)
                with self.assertRaises(ValueError):
                    summarize(changed)
                crossed = deepcopy(data)
                crossed["events"][index]["data"]["characteristic"] = data["events"][index ^ 1]["data"]["characteristic"]
                with self.assertRaises(ValueError):
                    summarize(crossed)

    def test_rejects_wrong_backend_unauthenticated_and_damaged_frames(self):
        for key, value in (("backend", "fixture"), ("executes_firmware", False)):
            data = evidence()
            data["status"][key] = value
            with self.assertRaises(ValueError):
                summarize(data)
        data = evidence()
        data["snapshot"]["g2"]["auth"] = False
        with self.assertRaises(ValueError):
            summarize(data)
        for key, value in (("hex", ""), ("hex", "zz00"), ("length", 3)):
            data = evidence()
            data["events"][0]["data"][key] = value
            with self.assertRaises(ValueError):
                summarize(data)

    @patch("mounted.HTTPConnection")
    def test_never_sends_control_token_to_an_external_or_ambiguous_address(self, connection):
        for address in ("http://localhost:12", "http://example.org:80", "https://127.0.0.1:20",
                        "http://127.0.0.1:8/?a", "http://user@127.0.0.1:1", "http://127.0.0.1:8/path"):
            with self.assertRaisesRegex(ValueError, "private firmware host"):
                control({"controlUrl": address, "controlToken": "private"}, "snapshot")
        connection.assert_not_called()

    @patch("mounted.HTTPConnection")
    def test_control_rejects_redirects_and_closes_the_stream(self, connection):
        socket = connection.return_value
        socket.getresponse.return_value.status = 307
        with self.assertRaisesRegex(ValueError, "rejected snapshot"):
            control({"controlUrl": "http://127.0.0.1:18888", "controlToken": "private"}, "snapshot")
        socket.request.assert_called_once()
        socket.close.assert_called_once()
