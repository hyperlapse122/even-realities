"""The native plan may change how the app is used, never what the firmware has to do."""
import io
import json
import unittest
from unittest import mock

from catalog import Catalog, plan_for, read_json
from live import NATIVE_UI, IPhone, PhoneApp, is_ready, native_plan, tally, Runner


class NativePlanTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.catalog = Catalog()
        cls.native = read_json(NATIVE_UI)

    def plan(self, name, native=None, platform="android"):
        action = self.catalog.native[self.catalog.test_ids[name]["id"]]
        return native_plan(self.catalog.entries[name], action, native or self.native, platform)

    def test_every_original_wire_and_state_expectation_survives_on_both_platforms(self):
        for name, entry in self.catalog.entries.items():
            for platform in ("android", "ios"):
                with self.subTest(name=name, platform=platform):
                    original, plan = plan_for(entry, platform, True), self.plan(name, platform=platform)
                    self.assertEqual([e for e in original["expect"] if "ui" not in e],
                                     [e for e in plan["expect"] if "ui" not in e])
                    self.assertEqual((original["outcome"], original["timeoutMs"]), (plan["outcome"], plan["timeoutMs"]))
                    self.assertEqual(bool(original["tap"]), bool(plan["tap"]))
                    if any("ui" in e for e in original["expect"]):
                        self.assertTrue(any("ui" in e for e in plan["expect"]))

    def test_overlay_cannot_replace_a_wire_expectation_or_drop_the_ui_one(self):
        name = "action-settings-g2-set-brightness"
        for ui in ([], [{"g2": {}}]):
            with self.subTest(ui=ui), self.assertRaises(ValueError):
                self.plan(name, {**self.native, "actions": {name: {"ui": ui}}})
        with self.assertRaises(ValueError):
            self.plan(name, {**self.native, "actions": {name: {"expect": []}}})

    def test_a_shared_control_takes_the_name_of_the_platform_that_draws_it(self):
        name = "action-ai-g2-even-ai-ask-mock"
        self.assertEqual(self.native["controls"]["ios"]["text=Question"], "ai-question")
        self.assertIn({"type": ["ai-question", "What time is it?"]}, self.plan(name, platform="ios")["steps"])
        self.assertIn({"type": ["text=Question", "What time is it?"]}, self.plan(name)["steps"])

    def test_an_early_stop_never_counts_as_a_pass(self):
        report = {"verdict": "failed", "steps": [{"outcome": o} for o in ("passed", "failed", "not_run", "not_run")]}
        self.assertEqual(tally(report), "failed: 2 not_run, 1 passed, 1 failed of 4")


class FakeChannel:
    """Answers like the app: `state` maps a target to what is on screen, `opens` maps a tap to the next page."""

    def __init__(self, page, opens):
        self.page, self.opens, self.taps = page, opens, []

    def send(self, payload):
        op, target = payload["op"], payload.get("target")
        answer = {"ok": True}
        if op == "tap":
            self.taps.append(target)
            self.page = self.opens.get((self.page, target), self.page)
        elif op == "read":
            answer = {"ok": True, "text": None} if target != f"screen-{self.page}" else {"ok": True, "text": "", "enabled": True}
        return mock.Mock(result=lambda timeout: answer)


class PhoneAppTest(unittest.TestCase):
    def open(self, page, opens, path):
        channel = FakeChannel(page, opens)
        app = PhoneApp(channel, lambda: True, io.StringIO())
        app.open(path)
        return channel.taps, app.screen

    def test_a_tab_that_kept_a_pushed_page_returns_to_its_root_first(self):
        opens = {("/", "tab=Gear"): "/more/devices", ("/more/devices", "tab=Gear"): "/more", ("/more", "tab-console"): "/more/console"}
        self.assertEqual(self.open("/", opens, "/more/console"), (["tab=Gear", "tab=Gear", "tab-console"], "/more/console"))

    def test_each_level_of_a_nested_page_is_opened(self):
        opens = {("/", "tab=Gear"): "/more", ("/more", "tab-settings"): "/more/settings",
                 ("/more/settings", "settings-units-toggle"): "/more/settings/units"}
        self.assertEqual(self.open("/", opens, "/more/settings/units")[1], "/more/settings/units")

    def test_both_apps_write_the_ready_phase_in_their_own_case(self):
        self.assertTrue(is_ready("READY") and is_ready("ready"))
        self.assertFalse(is_ready("already") or is_ready("Idle") or is_ready(None))


class PatienceTest(unittest.TestCase):
    def looks(self, clocks, status):
        """How often the runner looked. Each reading of the glasses' clock takes the next value."""
        clocks, looks = iter(clocks), []
        app = mock.Mock(read=lambda *_, **__: {"text": status})
        runner = Runner(app, mock.Mock(clock=lambda: next(clocks)), None, None)
        with mock.patch("live.until", side_effect=lambda seconds, poll: looks.append(poll(True))):
            runner.patient(8, lambda last: None, lambda value: False)
        return len(looks)

    def test_the_limit_runs_on_the_clock_of_the_glasses(self):
        self.assertEqual(self.looks([1000, 1500, 5000, 9000], "sent to the device"), 3)

    def test_a_slow_answer_is_seen_in_one_more_look(self):
        self.assertEqual(self.looks([0, 9000], "sent to the device"), 1)


class IPhoneTest(unittest.TestCase):
    UDID = "00000000-0000-0000-0000-00000000000A"

    def device(self, udid, booted=UDID):
        listed = json.dumps({"devices": {"iOS": [{"udid": booted}]}})
        with mock.patch.object(IPhone, "simctl", return_value=listed):
            return IPhone(udid)

    def test_only_a_booted_simulator_is_accepted_by_its_identifier(self):
        self.assertEqual(self.device(self.UDID).serial, self.UDID)
        for wrong in ("booted", "00008150-001122334455001C", "00000000-0000-0000-0000-00000000000B"):
            with self.subTest(udid=wrong), self.assertRaises(ValueError):
                self.device(wrong)

    def test_the_firmware_host_must_be_on_this_computer(self):
        phone = self.device(self.UDID)
        self.assertEqual(phone.reach("ws://127.0.0.1:4100/"), "ws://127.0.0.1:4100/")
        with self.assertRaises(ValueError):
            phone.reach("ws://10.0.0.2:4100/")


if __name__ == "__main__":
    unittest.main()
