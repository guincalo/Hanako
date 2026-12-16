import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import release_gate


class StableGateTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.apk = Path(directory.name) / "Hanako-fixture.apk"
        self.apk.write_bytes(b"fixture, not an Android package")
        self.sha = "a" * 40
        self.cert = "b" * 64
        self.tag = "v2.05"
        self.record = release_gate.candidate(self.apk, self.sha, self.tag, True, "fixture")
        self.receipt = {
            "sha256": self.record["sha256"],
            "evidence": "test report fixture",
            "devices": {
                "minimum_api": "fixture",
                "current_api": "fixture",
                "physical_arm64": "fixture",
            },
            "checks": {
                "fresh_install_and_launch": "pass",
                "upgrade_from_previous_stable": "pass",
                "send_receive_and_notifications": "pass",
                "ghost_mode_receipts": "pass",
                "local_history_and_export": "pass",
                "hide_sponsored_ads": "pass",
                "telemetry_and_feedback": "pass",
            },
        }

    def verify(self, tag=None):
        release_gate.verify_stable(
            self.apk, self.record, self.receipt,
            self.sha, tag or self.tag, self.cert, "fake-apksigner",
        )

    def test_exact_candidate_and_receipt(self):
        with patch("release_gate.subprocess.run") as signer:
            signer.return_value.stdout = f"Signer #1 certificate SHA-256 digest: {self.cert}\n"
            self.verify()
            self.assertTrue(signer.call_args.kwargs["check"])

    def test_changed_binary(self):
        self.apk.write_bytes(b"different bytes")
        with self.assertRaisesRegex(ValueError, "candidate record"):
            self.verify()

    def test_changed_digest_in_receipt(self):
        self.receipt["sha256"] = "0" * 64
        with self.assertRaisesRegex(ValueError, "device test evidence"):
            self.verify()

    def test_skipped_test(self):
        self.receipt["checks"]["upgrade_from_previous_stable"] = "skipped"
        with self.assertRaisesRegex(ValueError, "missing or failed"):
            self.verify()

    def test_sponsored_ads_check_is_required(self):
        for result in (None, "skipped", "fail"):
            with self.subTest(result=result), patch("release_gate.subprocess.run") as signer:
                if result is None:
                    self.receipt["checks"].pop("hide_sponsored_ads")
                else:
                    self.receipt["checks"]["hide_sponsored_ads"] = result
                signer.return_value.stdout = f"Signer #1 certificate SHA-256 digest: {self.cert}\n"
                with self.assertRaisesRegex(ValueError, "missing or failed checks: hide_sponsored_ads"):
                    self.verify()
                signer.assert_not_called()

    def test_missing_physical_device(self):
        del self.receipt["devices"]["physical_arm64"]
        with self.assertRaisesRegex(ValueError, "physical arm64"):
            self.verify()

    def test_debug_candidate(self):
        self.record["release_signed"] = False
        with self.assertRaisesRegex(ValueError, "release-signed"):
            self.verify()

    def test_wrong_version_tag(self):
        with self.assertRaisesRegex(ValueError, "commit/tag"):
            self.verify("v2.06")

    def test_preview_label(self):
        with self.assertRaisesRegex(ValueError, "version tag"):
            self.verify("v2.05-preview")

    def test_wrong_certificate(self):
        with patch("release_gate.subprocess.run") as signer:
            signer.return_value.stdout = "Signer #1 certificate SHA-256 digest: " + "c" * 64
            with self.assertRaisesRegex(ValueError, "trusted fingerprint"):
                self.verify()

    def test_android_signature_failure(self):
        with patch("release_gate.subprocess.run", side_effect=subprocess.CalledProcessError(1, "apksigner")):
            with self.assertRaises(subprocess.CalledProcessError):
                self.verify()


if __name__ == "__main__":
    unittest.main()
