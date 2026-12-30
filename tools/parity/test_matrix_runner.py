import unittest
from time import monotonic

from matrix_runner import filter_actions, plan_jobs


class MatrixPlanTest(unittest.TestCase):
    def setUp(self):
        self.devices = [
            {"platform": "ios", "id": "UDID", "name": "odd-par-x-ios1"},
            {"platform": "android", "id": "emulator-5556", "name": "odd-par-x-android1"},
            {"platform": "android", "id": "emulator-5558", "name": "odd-par-x-android2"},
        ]

    def test_whole_ordered_matrix_per_device_with_filter(self):
        jobs = plan_jobs(self.devices, "settings")
        self.assertEqual([job["device"] for job in jobs], self.devices)
        for job in jobs:
            self.assertEqual(job["args"], [job["platform"], "--reuse-build", "--only", "settings"])

    def test_whole_matrix_per_device_without_filter(self):
        jobs = plan_jobs(self.devices[:2])
        self.assertEqual([job["device"] for job in jobs], self.devices[:2])
        self.assertEqual([job["args"] for job in jobs],
                         [["ios", "--reuse-build"], ["android", "--reuse-build"]])


class MatrixFilterTest(unittest.TestCase):
    def setUp(self):
        self.entries = [{"action": action} for action in (
            "action-settings-g2-set-brightness",
            "action-console-ring-bind-to-glasses",
            "action-settings-r1-get",
        )]

    def test_javascript_regex_preserves_order(self):
        for pattern, expected in (
            ("^action-settings-(?:g2|r1)-", [self.entries[0], self.entries[2]]),
            ("console(?=-ring)", [self.entries[1]]),
            (r"(?<prefix>action)-\k<prefix>", []),
        ):
            with self.subTest(pattern=pattern):
                self.assertEqual(filter_actions(pattern, self.entries), expected)

    def test_named_group_matches_repeated_text(self):
        entries = [{"action": "same-same"}, {"action": "same-different"}]
        self.assertEqual(filter_actions(r"^(?<id>\w+)-\k<id>$", entries), entries[:1])

    def test_rejects_invalid_regex(self):
        with self.assertRaisesRegex(ValueError, "Invalid regular expression"):
            filter_actions("[", self.entries)

    def test_bounds_exponential_regex_then_runs_again(self):
        beginning = monotonic()
        with self.assertRaisesRegex(TimeoutError, "--only regex exceeded 200 ms"):
            filter_actions("^(a+)+$", [{"action": "a" * 80 + "!"}], timeout_ms=200)
        self.assertLess(monotonic() - beginning, 2)
        self.assertEqual(filter_actions("console", self.entries), [self.entries[1]])

    def test_rejects_malformed_parameters(self):
        for value in (0, False, -1, "200", 0.5, 86400001):
            with self.subTest(timeout=value), self.assertRaises(ValueError):
                filter_actions("", self.entries, timeout_ms=value)
        with self.assertRaises(ValueError):
            filter_actions([], self.entries)
        with self.assertRaises(ValueError):
            filter_actions("", [{"action": 42}])


class AndroidBuildTest(unittest.TestCase):
    def test_direct_emulators_and_shared_tunnel(self):
        from matrix_runner import android_bridge_route as route
        self.assertEqual(route("emulator-5554", {}), {"direct": True, "port": 47811})
        self.assertEqual(route("emulator-5558", {}), {"direct": True, "port": 47815})
        self.assertEqual(route("emulator-5558", {"MATRIX_BRIDGE_PORT": "49000"}),
                         {"direct": True, "port": 49000})
        tunnel = {"direct": False, "port": 47811}
        self.assertEqual(route("emulator-5558", {"MATRIX_ANDROID_REVERSE": "1"}), tunnel)
        self.assertEqual(route("usb-device", {}), tunnel)
        for port in ["invalid", "65536", "-1"]:
            with self.assertRaises(ValueError):
                route("emulator-5554", {"MATRIX_BRIDGE_PORT": port})

    def test_ensure_build_injects_route_and_invalidates_old_apk(self):
        import tempfile
        from pathlib import Path
        from matrix_runner import ensure_android_build
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp).resolve()
            (root / "source.kt").write_text("fixture")
            manifest = {"inputs": ["source.kt"], "settings": {}}
            urls = []

            def build(directory, env):
                urls.append(env["EVEN_EMULATOR_WS_URL"])
                app = directory / "app-release.apk"
                app.write_text(urls[-1])
                return app.name

            output = root / "output"
            for reverse, target in [("0", "10.0.2.2:47815"), ("1", "127.0.0.1:47811")]:
                for _ in range(2):
                    record = ensure_android_build(root, manifest, output, "emulator-5558",
                                                  {"MATRIX_ANDROID_REVERSE": reverse}, build)
                    self.assertEqual(record["port"], int(target.split(":")[-1]))
                    self.assertEqual((output / record["app"]).read_text(), f"ws://{target}/")
            self.assertEqual(urls, ["ws://10.0.2.2:47815/", "ws://127.0.0.1:47811/"])

    def test_plan_cli_filters_each_platform_and_returns_expected_outcomes(self):
        from unittest.mock import patch
        from validate import parser_for_cli, run
        args = parser_for_cli().parse_args(["plan", "--android", "emulator-5558", "--ios", "sim",
                                            "--only", "^action-settings-g2-set-brightness$"])
        with patch.dict("os.environ", {}, clear=True):
            code, data = run(args)
        self.assertEqual(code, 0)
        android, ios = data["jobs"]
        self.assertEqual(android["buildEnvironment"], {"EVEN_EMULATOR_WS_URL": "ws://10.0.2.2:47815/"})
        for job in [android, ios]:
            self.assertEqual(job["actions"], [{"testID": "action-settings-g2-set-brightness", "expected": "pass"}])
