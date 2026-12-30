from http.client import HTTPConnection
import json
import unittest
from urllib.parse import urlsplit

from channel import DriverChannel


class ChannelTest(unittest.TestCase):
    def setUp(self):
        self.driver = DriverChannel()
        self.addCleanup(self.driver.close)
        self.url = urlsplit(self.driver.url)

    def request(self, path, body=None):
        conn = HTTPConnection(self.url.hostname, self.url.port, timeout=3)
        try:
            conn.request("GET" if body is None else "POST", self.url.path + path, body)
            reply = conn.getresponse()
            return reply.status, reply.read()
        finally:
            conn.close()

    def test_sequence_validation_duplicate_and_unknown_results(self):
        first, second = [self.driver.send({"op": "read", "target": t}) for t in ["first", "second"]]
        for bad in ["{", "{}", '{"seq":0}', '{"seq":1.5}', '{"seq":"1"}', '{"seq":true}',
                    '{"seq":9007199254740992}', '{"seq":2,"seq":1}', 'null', '[]']:
            self.assertEqual(self.request("/result", bad)[0], 400)
        self.assertEqual(self.request("/result", '{"seq":999,"ok":true}')[0], 200)
        self.assertFalse(first.done() or second.done())
        for seq, text in [(1, "first"), (1, "duplicate"), (2, "second")]:
            message = json.dumps({"seq": seq, "text": text, "ok": True})
            self.assertEqual(self.request("/result", message)[0], 200)
        self.assertEqual(first.result(2)["text"], "first")
        self.assertEqual(second.result(2)["text"], "second")

    def test_delivered_commands_are_independent_and_close_cancels_waiters(self):
        cancelled = self.driver.send({"op": "read", "target": "discard"})
        self.assertTrue(cancelled.cancel())
        pending = self.driver.send({"op": "read", "target": "visible"})
        self.assertEqual(self.request("/invalid")[0], 404)
        status, message = self.request("/next")
        self.assertEqual(status, 200)
        self.assertEqual(json.loads(message), {"seq": 2, "op": "read", "target": "visible"})
        self.driver.close()
        self.driver.close()
        self.assertTrue(pending.cancelled())
        with self.assertRaises(ValueError):
            self.driver.send({"op": "read"})
