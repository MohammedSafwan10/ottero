#!/usr/bin/env python3
"""Verify a direct-distribution APK before adding it to the update catalog."""

import argparse
from pathlib import Path
import re
import subprocess
import tomllib


# Public certificate fingerprint from the published v0.4.4 APK. Keep the same
# signer so Android accepts this package as an update to an existing install.
SIGNER_SHA256 = "d9a1c6e72bcc3392d0ddd6e2adc9fcc16e609fd93a61546cd3c6a6d4113b2fc4"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    parser.add_argument("build_tools", type=Path)
    args = parser.parse_args()

    root = Path(__file__).resolve().parent.parent
    with (root / "Cargo.toml").open("rb") as config:
        version = tomllib.load(config)["workspace"]["package"]["version"]
    gradle = (root / "apps/android/app/build.gradle.kts").read_text(encoding="utf-8")

    application_ids = re.findall(r'^\s*applicationId\s*=\s*"([^"]+)"', gradle, re.M)
    version_names = re.findall(r'^\s*versionName\s*=\s*"([^"]+)"', gradle, re.M)
    version_codes = re.findall(r"^\s*versionCode\s*=\s*(\d+)\s*$", gradle, re.M)
    if application_ids != ["com.nexdark.ottero"] or len(version_codes) != 1:
        parser.error("Expected one Ottero application ID and version code in Gradle.")
    if version_names != [version]:
        parser.error("Android versionName must match the workspace version.")

    certs = subprocess.check_output(
        [args.build_tools / "apksigner", "verify", "--print-certs", args.apk],
        text=True,
    )
    fingerprints = re.findall(
        r"^Signer #\d+ certificate SHA-256 digest: ([0-9a-fA-F]+)$", certs, re.M
    )
    if [fingerprint.lower() for fingerprint in fingerprints] != [SIGNER_SHA256]:
        parser.error("The APK must be signed by the permanent Ottero release certificate.")

    badging = subprocess.check_output(
        [args.build_tools / "aapt", "dump", "badging", args.apk], text=True
    )
    package_line = next(
        (line for line in badging.splitlines() if line.startswith("package: ")), ""
    )
    properties = dict(re.findall(r"(\w+)='([^']*)'", package_line))
    expected = {
        "name": application_ids[0],
        "versionCode": version_codes[0],
        "versionName": version,
    }
    if any(properties.get(field) != value for field, value in expected.items()):
        parser.error("The APK application ID or version does not match the release configuration.")

    print(f"Verified Android release signer and manifest ({version}, code {version_codes[0]}).")


if __name__ == "__main__":
    main()
