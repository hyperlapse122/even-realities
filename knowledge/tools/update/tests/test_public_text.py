import runpy
import unittest
from pathlib import Path


check_public_text = runpy.run_path(str(Path(__file__).resolve().parents[1] / "verify_assets.py"))["check_public_text"]


class PublicTextTest(unittest.TestCase):
    def test_localization_does_not_relax_research_or_personal_path_checks(self):
        errors = []
        check_public_text(Path("docs/migration/report.ko.md"), "\uac00", errors)
        check_public_text(Path("knowledge/docs/record.md"), "\uac00", errors)
        self.assertEqual(len(errors), 1)
        self.assertIn("non-English text", errors[0])
        check_public_text(Path("docs/migration/report.ko.md"), "/" + "Users/guest", errors)
        self.assertIn("personal path", errors[1])

    def test_only_two_exact_pointers_in_the_decoding_module_are_exempt(self):
        module = Path("crates/even-sdk/src/even_ai.rs")
        base = "/" + "home/suggestions"
        errors = []
        check_public_text(module, f'"{base}" "{base}/0/0"', errors)
        self.assertEqual(errors, [])
        check_public_text(module, f'"{base}/file"', errors)
        check_public_text(Path("example.rs"), f'"{base}"', errors)
        self.assertEqual(len(errors), 2)
        self.assertTrue(all("personal path" in error for error in errors))
