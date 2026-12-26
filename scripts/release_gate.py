#!/usr/bin/env python3
"""Record an APK candidate; verify evidence before manually promoting it."""

import argparse
import hashlib
import json
import re
import subprocess
from pathlib import Path

STABLE_TAG = re.compile(r"v[0-9]+(?:\.[0-9]+){1,2}")
COMMIT = re.compile(r"[a-f0-9]{40}")
DIGEST = re.compile(r"[a-f0-9]{64}")
CHECKS = (
    "fresh_install_and_launch",
    "upgrade_from_previous_stable",
    "send_receive_and_notifications",
    "ghost_mode_receipts",
    "local_history_and_export",
    "hide_sponsored_ads",
    "telemetry_and_feedback",
)


def sha256(path):
    with path.open("rb") as binary:
        return hashlib.file_digest(binary, "sha256").hexdigest()


def candidate(apk, commit, tag, signed, build_run):
    if not COMMIT.fullmatch(commit):
        raise ValueError("use the full source commit SHA")
    return {
        "apk": apk.name,
        "sha256": sha256(apk),
        "commit": commit,
        "tag": tag,
        "release_signed": signed,
        "build_run": build_run,
    }


def cert_digest(value):
    return value.replace(":", "").lower()


def verify_stable(apk, record, receipt, commit, tag, expected_cert, apksigner):
    if not STABLE_TAG.fullmatch(tag):
        raise ValueError("stable releases require a version tag, not a build label")
    if not COMMIT.fullmatch(commit) or record.get("commit") != commit or record.get("tag") != tag:
        raise ValueError("candidate source commit/tag does not match the release")
    if record.get("release_signed") is not True:
        raise ValueError("candidate was not marked as release-signed by the build")
    digest = sha256(apk)
    if record.get("apk") != apk.name or record.get("sha256") != digest:
        raise ValueError("APK does not match the candidate record")
    if receipt.get("sha256") != digest:
        raise ValueError("device test evidence does not match this APK")
    if not str(receipt.get("evidence") or "").strip():
        raise ValueError("record where the device verification is documented")
    devices = receipt.get("devices")
    if not isinstance(devices, dict) or any(
        not isinstance(devices.get(key), str) or not devices[key].strip()
        for key in ("minimum_api", "current_api", "physical_arm64")
    ):
        raise ValueError("record minimum API, current API and physical arm64 device coverage")
    checks = receipt.get("checks")
    if not isinstance(checks, dict):
        raise ValueError("device check results are missing")
    missing = [check for check in CHECKS if checks.get(check) != "pass"]
    if missing:
        raise ValueError("missing or failed checks: " + ", ".join(missing))

    trusted = cert_digest(expected_cert)
    if not DIGEST.fullmatch(trusted):
        raise ValueError("expected signing certificate must be a SHA-256 fingerprint")
    signer = subprocess.run(
        [apksigner, "verify", "--print-certs", str(apk.resolve())],
        capture_output=True,
        text=True,
        check=True,
    )
    certs = re.findall(r"^Signer #[0-9]+ certificate SHA-256 digest: ([0-9a-fA-F:]+)$", signer.stdout, re.M)
    if [cert_digest(cert) for cert in certs] != [trusted]:
        raise ValueError("APK signing certificate does not match the trusted fingerprint")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    modes = parser.add_subparsers(dest="mode", required=True)
    record = modes.add_parser("record")
    stable = modes.add_parser("verify-stable")
    for mode in (record, stable):
        mode.add_argument("--apk", type=Path, required=True)
        mode.add_argument("--commit", required=True)
        mode.add_argument("--tag", required=True)
    record.add_argument("--output", type=Path, required=True)
    record.add_argument("--build-run", default="")
    record.add_argument("--release-signed", action="store_true")
    stable.add_argument("--candidate", type=Path, required=True)
    stable.add_argument("--receipt", type=Path, required=True)
    stable.add_argument("--expected-cert", required=True)
    stable.add_argument("--apksigner", default="apksigner")
    args = parser.parse_args()

    try:
        if args.mode == "record":
            result = candidate(args.apk, args.commit, args.tag, args.release_signed, args.build_run)
            args.output.write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
        else:
            verify_stable(
                args.apk, json.loads(args.candidate.read_text(encoding="utf-8")),
                json.loads(args.receipt.read_text(encoding="utf-8")),
                args.commit, args.tag, args.expected_cert, args.apksigner,
            )
            print("APK, release signature and device test receipt match. Nothing was published.")
    except subprocess.CalledProcessError:
        parser.exit(1, "Release blocked: apksigner failed to verify the APK.\n")
    except (AttributeError, OSError, TypeError, ValueError) as error:
        parser.exit(1, f"Release blocked: {error}\n")


if __name__ == "__main__":
    main()
