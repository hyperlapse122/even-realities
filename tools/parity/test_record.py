import unittest

from record import merge


def report(outcome, run="a", evidence=("wire_in g2_r/5401#7", "ui ai-last-answer='private words'"), platform="android"):
    return {"matrix": {"platform": platform, "run_id": run,
                       "entries": {"action-x": {"plan": "pass", "evidence": list(evidence)}}},
            "steps": [{"id": "action-x", "outcome": outcome}]}


class RecordTest(unittest.TestCase):
    def test_screen_words_stay_private_and_the_wire_reference_is_kept(self):
        self.assertEqual(merge({}, [report("passed")])["action-x"]["evidence"],
                         ["wire_in g2_r/5401#7", "ui ai-last-answer"])

    def test_the_newest_run_decides_and_unrun_steps_change_nothing(self):
        self.assertEqual(merge({}, [report("passed"), report("failed")]), {})
        self.assertEqual(merge({}, [report("failed"), report("passed", "b")])["action-x"]["run"], "b")
        self.assertEqual(merge({}, [report("passed"), report("not_run")])["action-x"]["run"], "a")

    def test_a_run_only_counts_for_its_own_platform(self):
        self.assertIn("action-x", merge({}, [report("passed", platform="ios")], "ios"))
        with self.assertRaises(ValueError):
            merge({}, [report("passed"), report("passed", platform="ios")])


if __name__ == "__main__":
    unittest.main()
