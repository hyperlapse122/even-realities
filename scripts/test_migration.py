"""Evidence requirements for the native action inventory."""
import json
from pathlib import Path
import tempfile
import unittest

from tools.migration import verify_ios_evidence, verify_ios_live


class PairingEvidenceTests(unittest.TestCase):
    def test_pairing_requires_binding_in_the_same_observation(self):
        action = "action.devices.start-offline-pairing"
        ready = dict(g2LeftReadyAfter=True, g2RightReadyAfter=True, r1ReadyAfter=True)
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "attempt.json"
            for evidence in (ready, dict(ready, offlinePaired=False),
                             dict(ready, offlinePaired=False, linked=True),
                             dict(ready, offlinePaired=True, linked=False)):
                with self.subTest(evidence=evidence):
                    path.write_text(json.dumps(evidence))
                    with self.assertRaisesRegex(ValueError, "completed binding"):
                        verify_ios_evidence(action, path)
            for flag in ("linked", "offlinePaired"):
                path.write_text(json.dumps({**ready, flag: True}))
                verify_ios_evidence(action, path)


class LiveEvidenceTests(unittest.TestCase):
    def test_an_exercised_action_needs_its_own_run_with_the_same_outcome(self):
        live = {"action-x": {"plan": "pass", "run": "a", "evidence": ["wire_in g2_r/5401#7"]}}
        verify_ios_live("action-x", "pass", live)
        for key, plan, runs in (("action-y", "pass", live), ("action-x", "firmware_rejected", live),
                                ("action-x", "pass", {"action-x": {**live["action-x"], "evidence": []}})):
            with self.subTest(key=key, plan=plan), self.assertRaises(ValueError):
                verify_ios_live(key, plan, runs)


class StartupMetadataTests(unittest.TestCase):
    def test_production_manifests_do_not_embed_an_emulator_override(self):
        root = Path(__file__).resolve().parents[1]
        for relative in ("android/app/src/main/AndroidManifest.xml",
                         "apple/Example/EvenRealitiesExample/Info.plist"):
            with self.subTest(manifest=relative):
                metadata = (root / relative).read_text().lower()
                for marker in ("evenemulator", "even_emulator", "ws://", "wss://"):
                    self.assertNotIn(marker, metadata)


class SimulatorBindingEvidenceTests(unittest.TestCase):
    def test_pairing_requires_ui_and_firmware_in_one_capture(self):
        action = "action.devices.start-offline-pairing"
        ui = dict(g2Ready=True, r1Ready=True, linked=True, pairingComplete=True)
        snapshot = dict(g2Authenticated=True)
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "attempt.json"
            observation = dict(ui=ui, firmwareSnapshot=snapshot, screenshot="evidence/attempt.png")
            path.write_text(json.dumps(observation))
            with self.assertRaisesRegex(ValueError, "screenshot"):
                verify_ios_evidence(action, path)
            path.with_suffix(".png").touch()
            verify_ios_evidence(action, path)
            for changed in (dict(linked=False), dict(offlinePaired=False),
                            dict(firmwareSnapshot={}), *(dict(ui={**ui, k: False}) for k in ui)):
                with self.subTest(changed=changed):
                    path.write_text(json.dumps({**observation, **changed}))
                    with self.assertRaisesRegex(ValueError, "completed binding"):
                        verify_ios_evidence(action, path)
