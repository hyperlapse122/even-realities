"""A thread stands in for the workbench's half of the request folder."""
import json
from pathlib import Path
import tempfile
from threading import Event, Thread
import time
import unittest

from gpui import PAGE, PNG, Session
from mounted import control


class SessionTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)

    def serve(self, answer):
        """Take each request once and publish its answer whole, as the workbench does."""
        stopped = Event()

        def loop():
            while not stopped.is_set():
                try:
                    request = json.loads((self.root / "request").read_text())
                except FileNotFoundError:
                    time.sleep(0.001)
                    continue
                (self.root / "request").unlink()
                data = answer(request)
                (self.root / "pending").write_bytes(data if isinstance(data, bytes) else json.dumps(data).encode())
                (self.root / "pending").replace(self.root / f"response-{request['id']}")
        thread = Thread(target=loop)
        thread.start()
        self.addCleanup(thread.join)
        self.addCleanup(stopped.set)

    def test_a_late_answer_is_never_read_as_the_next(self):
        session = Session(self.root, stall=0.05)
        with self.assertRaisesRegex(ValueError, "did not answer status"):
            session.ask("status")
        (self.root / "request").unlink()
        (self.root / "response-1").write_text('"late"')
        session.stall = 10
        self.serve(lambda request: [request["op"], request["untilMs"]])
        self.assertEqual(session.ask("clock", untilMs=5), ["clock", 5])

    def test_events_are_paged_in_order(self):
        events = [{"seq": n} for n in range(1, PAGE * 2 + 6)]
        self.serve(lambda request: [e for e in events if e["seq"] > request["since"]][:PAGE])
        session = Session(self.root, stall=10)
        self.assertEqual(session.events(3, 20000), events[3:])
        self.assertEqual(session.events(0, 10), events[:10])

    def test_pictures_pass_through_and_refusals_are_errors(self):
        self.serve(lambda request: PNG + b"pixels" if request["op"] == "lens" else {"matrixError": "unknown request"})
        session = Session(self.root, stall=10)
        self.assertEqual(session.ask("lens"), PNG + b"pixels")
        with self.assertRaisesRegex(ValueError, "refused nothing: unknown request"):
            session.ask("nothing")

    def test_a_stopped_workbench_ends_the_wait(self):
        with self.assertRaisesRegex(ValueError, "stopped"):
            Session(self.root, alive=lambda: False).ask("status")

    def test_action_runs_reach_the_workbench_in_place_of_the_http_controller(self):
        startup = {"control": lambda method, params: (method, params)}
        self.assertEqual(control(startup, "snapshot"), ("snapshot", {}))


if __name__ == "__main__":
    unittest.main()
