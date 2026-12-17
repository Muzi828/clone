"""Audit the Android manifest delivered by the build, not Java source patterns.

Usage after assembling:
  python tests/check-privacy.py
  python tests/check-privacy.py --manifest path/to/merged/AndroidManifest.xml

--source audits host + engine source declarations before a build. It cannot detect
permissions or exported components introduced by transitive dependencies.
This is a packaging guard, not a proof of runtime isolation.
"""
from __future__ import annotations

import argparse
from pathlib import Path
import sys
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
ANDROID = "{http://schemas.android.com/apk/res/android}"
TOOLS = "{http://schemas.android.com/tools}"
FOREGROUND = {"ACCESS_FINE_LOCATION", "ACCESS_COARSE_LOCATION"}
FORBIDDEN = {
    "READ_EXTERNAL_STORAGE", "WRITE_EXTERNAL_STORAGE", "MANAGE_EXTERNAL_STORAGE",
    "MANAGE_MEDIA", "ACCESS_MEDIA_LOCATION", "READ_MEDIA_IMAGES", "READ_MEDIA_VIDEO",
    "READ_MEDIA_AUDIO", "READ_MEDIA_VISUAL_USER_SELECTED", "ACCESS_FINE_LOCATION",
    "ACCESS_COARSE_LOCATION", "ACCESS_BACKGROUND_LOCATION", "ACCESS_MOCK_LOCATION",
    "INSTALL_PACKAGES", "DELETE_PACKAGES", "REQUEST_DELETE_PACKAGES",
    "READ_CONTACTS", "WRITE_CONTACTS", "READ_SMS", "RECEIVE_SMS", "SEND_SMS",
    "READ_CALL_LOG", "WRITE_CALL_LOG", "READ_PHONE_STATE", "GET_ACCOUNTS",
}


def inspect(path: Path, is_host: bool) -> tuple[list[str], int]:
    errors = []
    document = ET.parse(path).getroot()
    permission_count = 0
    requested = set()
    for element in document:
        if not element.tag.startswith("uses-permission"):
            continue
        if element.get(TOOLS + "node") == "remove":
            continue
        name = element.get(ANDROID + "name", "")
        permission_count += 1
        if not name.startswith("android.permission."):
            continue
        short = name.rsplit(".", 1)[1]
        requested.add(short)
        if short in FORBIDDEN and not (is_host and short in FOREGROUND):
            errors.append(f"Sensitive phone-wide permission is packaged: {name}")

    application = document.find("application")
    if application is None:
        return ["Manifest has no application element"], permission_count
    if is_host and application.get(ANDROID + "allowBackup") != "false":
        errors.append("Host backup must explicitly be disabled for private clone/photo data")
    if is_host:
        if not FOREGROUND.issubset(requested):
            errors.append("Missing the foreground approximate/precise permission pair")
        if "REQUEST_INSTALL_PACKAGES" not in requested:
            errors.append("Missing user-confirmed installer permission")
        if "POST_NOTIFICATIONS" not in requested:
            errors.append("Missing host notification permission")
        if not any(n.get(ANDROID + "name", "").endswith(".InstallResultReceiver")
                   and n.get(ANDROID + "exported") == "false" for n in application.findall("receiver")):
            errors.append("Missing private installation status receiver")
        for page in (".LocationActivity", ".AppPickerActivity", ".UpdateActivity"):
            if not any(n.get(ANDROID + "name", "").endswith(page) and
                       n.get(ANDROID + "exported") == "false" for n in application.findall("activity")):
                errors.append(f"Missing private host activity: {page}")
    pickers = [node for node in application.findall("activity")
               if node.get(ANDROID + "name", "").endswith(".SelectedPhotoPickerActivity")]
    for node in pickers:
        if node.get(ANDROID + "exported") != "false":
            errors.append("SelectedPhotoPickerActivity must explicitly be unexported")

    for node in application:
        if node.tag not in {"activity", "activity-alias", "service", "receiver", "provider"}:
            continue
        name = node.get(ANDROID + "name", "<unnamed>")
        exported = node.get(ANDROID + "exported")
        if node.tag == "provider":
            if exported != "false":
                errors.append(f"Container provider is not explicitly private: {name}")
            if node.get(ANDROID + "grantUriPermissions") == "true":
                errors.append(f"Container provider can grant external file access: {name}")
        if exported != "true":
            continue
        launcher = name in {".MainActivity", "com.clonebox.app.MainActivity"}
        protected_job = node.tag == "service" and node.get(ANDROID + "permission") == "android.permission.BIND_JOB_SERVICE"
        if not launcher and not protected_job:
            errors.append(f"Unexpected exported component: {name}")
    return errors, permission_count


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    group = parser.add_mutually_exclusive_group()
    group.add_argument("--manifest", type=Path)
    group.add_argument("--source", action="store_true")
    args = parser.parse_args()
    if args.source:
        manifests = [(ROOT / "app/src/main/AndroidManifest.xml", True),
                     (ROOT / "vendor/VirtualApp/lib/src/main/AndroidManifest.xml", False)]
        mode = "source declarations only (merged artifact not checked)"
    else:
        path = args.manifest
        if path is None:
            candidates = list((ROOT / "app/build/intermediates/merged_manifests/debug").glob("**/AndroidManifest.xml"))
            if not candidates:
                print("No merged debug manifest. Build the APK first or use --source for a limited declaration audit.", file=sys.stderr)
                return 2
            path = max(candidates, key=lambda candidate: candidate.stat().st_mtime_ns)
        manifests = [(path, True)]
        mode = "merged build artifact"

    total_permissions = 0
    failures = []
    for path, is_host in manifests:
        try:
            errors, count = inspect(path, is_host)
            total_permissions += count
            failures.extend(f"{path}: {error}" for error in errors)
        except (OSError, ET.ParseError) as error:
            failures.append(f"{path}: {error}")
    if failures:
        print("Manifest privacy audit FAILED:", file=sys.stderr)
        print("\n".join(failures), file=sys.stderr)
        return 1
    print(f"Manifest privacy audit PASS: {mode}; {total_permissions} permission declarations inspected.")
    print("Runtime image isolation, native hooks and target-app compatibility still require device tests.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
