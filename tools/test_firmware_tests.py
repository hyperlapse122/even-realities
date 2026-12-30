import json
from pathlib import Path
import tempfile
import unittest
from unittest import mock

import firmware_tests as gate


class FirmwareTests(unittest.TestCase):
    def test_reads_only_test_names_from_a_listing(self):
        listing = "a::b: test\nc: benchmark\n\n1 test, 1 benchmark\n"
        self.assertEqual(gate.ignored_tests(listing), ["a::b"])

    def test_reads_test_programs_from_cargo_messages(self):
        artifact = {"reason": "compiler-artifact", "manifest_path": "/w/crates/x/Cargo.toml",
                    "executable": "/w/target/x", "profile": {"test": True}}
        lines = [artifact, {**artifact, "profile": {"test": False}}, {**artifact, "executable": None},
                 {"reason": "build-finished"}]
        self.assertEqual(gate.executables("\n".join(map(json.dumps, lines)) + "\nnoise"),
                         [("/w/target/x", Path("/w/crates/x"))])

    def test_names_what_it_cannot_run(self):
        self.assertIn("benchmark", gate.external_reason("module::dual_advance_trace"))
        self.assertIsNone(gate.external_reason("module::signal_shutdown_and_private_evidence"))

    def test_a_skipped_case_is_not_a_pass(self):
        with tempfile.TemporaryDirectory() as folder:
            Path(folder, "TEST-a.xml").write_text(
                '<testsuite><testcase classname="A" name="ok"/>'
                '<testcase classname="A" name="skip"><skipped/></testcase>'
                '<testcase classname="A" name="bad"><failure/></testcase></testsuite>')
            self.assertEqual(gate.junit_cases(folder), {"A.ok": "passed", "A.skip": "skipped", "A.bad": "failure"})

    def test_a_later_run_settles_a_skip_but_never_hides_a_failure(self):
        results = {}
        gate.merge_outcomes(results, {"A.skip": "skipped", "A.bad": "failure", "A.ok": "passed", "A.left": "skipped"})
        gate.merge_outcomes(results, {"A.skip": "passed", "A.bad": "passed", "A.ok": "failure"})
        self.assertEqual(results, {"A.skip": "passed", "A.bad": "failure", "A.ok": "failure", "A.left": "skipped"})

    def test_reads_swift_outcomes_and_counts_only_a_finished_pass(self):
        output = """Test Case '-[M.A testOk]' started.
Test Case '-[M.A testOk]' passed (0.1 seconds).
Test Case '-[M.A testSkip]' started.
/x.swift:9: -[M.A testSkip] : Test skipped - no firmware
Test Case '-[M.A testSkip]' skipped (0.1 seconds).
Test Case '-[M.A testBad]' started.
Test Case '-[M.A testBad]' failed (0.1 seconds).
Test Case '-[M.A testCrash]' started.
"""
        self.assertEqual(gate.swift_outcomes(output), {
            "M.A/testOk": "passed", "M.A/testSkip": "skipped", "M.A/testBad": "failed",
            "M.A/testCrash": "did not finish"})

    def test_a_swift_test_without_a_result_fails(self):
        with tempfile.TemporaryDirectory() as folder, \
                mock.patch.object(gate.subprocess, "run") as run, mock.patch("builtins.print"):
            run.side_effect = lambda *_, stdout, **__: stdout.write(
                b"Test Case '-[M.A testOk]' passed (0.1 seconds).\nTest Case '-[M.A testSkip]' skipped (0 seconds).\n")
            results = gate.run_swift((Path("x.xctest"), ["M.A/testOk", "M.A/testSkip", "M.A/testLost"]),
                                     {}, Path(folder), 1)
        self.assertEqual(results, [("M.A/testOk", True), ("M.A/testSkip", False), ("M.A/testLost", False)])

    def test_swift_tests_with_their_own_host_run_alone_and_the_longest_first(self):
        install = f"EvenRealitiesTests.BridgeTransportTests/{gate.SWIFT_LONGEST}"
        names = ["EvenRealitiesTests.A/testOne", "EvenRealitiesTests.A/testTwo",
                 "EvenRealitiesHostTestingTests.B/testHost", "EvenRealitiesTests.BridgeTransportTests/testPair", install]
        self.assertEqual(gate.swift_groups(names), [[install], names[:2], [names[2]], [names[3]]])

    def test_swift_app_command_names_the_simulator_and_its_set(self):
        startup = {"url": "ws://h/x", "token": "t", "controlUrl": "http://h/c", "controlToken": "c"}
        command = gate.swift_app_command("test-without-building", "UDID-1", "/sims", startup)
        self.assertIn("platform=iOS Simulator,id=UDID-1", command)
        self.assertIn("-DVTSimulatorSetLocation=/sims", command)
        self.assertIn("EVEN_TEST_CONTROL_TOKEN=c", command)
        # An unsigned app has no Keychain, so it forgets the chosen emulator.
        self.assertIn("CODE_SIGN_IDENTITY=-", command)
        self.assertFalse([a for a in gate.swift_app_command("build-for-testing", "U", None) if "SetLocation" in a])

    def test_every_app_test_class_belongs_to_one_run_except_the_matrix_driver(self):
        with tempfile.TemporaryDirectory() as folder:
            example = Path(folder)
            for file, text in {"Tests/EvenAiVoiceTests": "func testA() {}\nfunc testB() {}",
                               "UITests/Flows": "final class Flows: ExampleTestCase {\n}\nfinal class Update: ExampleTestCase {",
                               "UITests/ExampleTestCase": "class ExampleTestCase: XCTestCase {",
                               "UITests/MatrixDriverTests": "final class MatrixDriverTests: XCTestCase {"}.items():
                path = example / f"{gate.SWIFT_APP}{file}.swift"
                path.parent.mkdir(exist_ok=True)
                path.write_text(text)
            self.assertEqual([name for name, _ in gate.swift_app_parts(example)], ["unit", "Flows", "Update", "testA", "testB"])


if __name__ == "__main__":
    unittest.main()
