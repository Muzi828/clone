"""Check the packaged manifests and contents, for lab or companion builds."""
from pathlib import Path
import os
import re
import subprocess
import argparse
from zipfile import ZipFile

parser = argparse.ArgumentParser()
parser.add_argument("--blackbox", action="store_true")
parser.add_argument("--compat", type=Path)
args = parser.parse_args()
bbr = args.blackbox or args.compat is not None
ROOT = Path(__file__).resolve().parents[2]
BASE = ROOT / "tests" / ("blackbox-lab" if bbr else "engine-lab")
package = "com.clonebox.bbrlab" if bbr else "com.clonebox.nestlab"
activity = "top.niunaijun.blackbox.LabActivity" if bbr else "com.coke.nestspace.CloneLabActivity"
SDK = Path(os.environ.get("ANDROID_HOME") or ROOT / ".toolchain/android-sdk")
AAPT = SDK / "build-tools/36.0.0" / ("aapt.exe" if os.name == "nt" else "aapt")
APK = BASE / "build/outputs/apk/debug" / (
    "CloneBoxBlackBoxLab-debug.apk" if bbr else "CloneBoxNestLab-debug.apk")
PROBE = ROOT / "app/build/device-lab/staged/location-probe.apk"
if args.compat:
    package = "com.clonebox.compat"
    APK = args.compat


def require(ok, message):
    if not ok:
        raise RuntimeError(message)


with ZipFile(APK) as apk:
    files = apk.namelist()
    require(not any(f.startswith("lib/") or f.endswith(".so") for f in files), "Native library")
    if args.compat:
        require(not any(f.endswith(".apk") for f in files), "Lab asset in release")
        for f in files:
            if f.endswith(".dex"):
                dex = apk.read(f)
                require(b"Ltop/niunaijun/blackbox/LabActivity;" not in dex, "Lab activity in release")
                require(b"logs-sender-api" not in dex, "Unexpected log sender")
    else:
        expected_probes = {"assets/location-probe.apk"}
        web_probe = ROOT / "build/webview-probe.apk"
        if bbr and web_probe.is_file():
            expected_probes.add("assets/webview-probe.apk")
            require(apk.read("assets/webview-probe.apk") == web_probe.read_bytes(), "Stale web probe")
        require(sorted(f for f in files if f.endswith(".apk")) == sorted(expected_probes), "Nested APK")
        require(apk.read("assets/location-probe.apk") == PROBE.read_bytes(), "Stale probe")
    license_name = "BlackBoxReborn-LICENSE" if bbr else "NestSpace-LICENSE"
    source = ROOT / "build" / ("engine-bbr" if bbr else "engine-nest")
    require(apk.read("assets/" + license_name).replace(b"\r\n", b"\n") ==
            (source / "LICENSE").read_bytes().replace(b"\r\n", b"\n"),
            "Missing or changed license")

manifest = subprocess.check_output([AAPT, "dump", "xmltree", APK, "AndroidManifest.xml"],
                                   encoding="utf-8")
require(f'A: package="{package}"' in manifest, "Wrong package")
require("E: intent-filter" not in manifest, "Unexpected intent filter")
require(re.search(r'android:allowBackup\(\w+\)=\(type 0x12\)0x0\b', manifest), "Backups enabled")
permissions = set()
public = []
control = "com.clonebox.compat.permission.CONTROL"
signature = False
for element in re.split(r"(?m)^ +E: ", manifest):
    kind = element.split(" ", 1)[0]
    attrs = dict(re.findall(r'android:(\w+)\(\w+\)="([^"]+)"', element))
    if kind.startswith("uses-permission"):
        permissions.add(attrs["name"])
    if kind == "permission" and attrs.get("name") == control:
        signature = bool(re.search(r'android:protectionLevel\(\w+\)=\(type 0x1[01]\)0x2\b', element))
    if kind in {"activity", "activity-alias", "receiver", "service", "provider"}:
        if not re.search(r'android:exported\(\w+\)=\(type 0x12\)0x0\b', element):
            public.append((kind, attrs["name"], attrs.get("permission")))
expected = {"android.permission.INTERNET", "android.permission.ACCESS_NETWORK_STATE"}
if args.compat:
    expected.update({"android.permission.POST_NOTIFICATIONS", "android.permission.QUERY_ALL_PACKAGES",
                     "android.permission.ACCESS_COARSE_LOCATION", "android.permission.ACCESS_FINE_LOCATION",
                     "android.permission.ACCESS_BACKGROUND_LOCATION",
                     "com.android.permission.GET_INSTALLED_APPS"})
    require("top.niunaijun.blackbox.AccessActivity" in manifest, "Missing private card settings")
if bbr:
    expected.add("android.permission.ACCESS_WIFI_STATE")
    expected.add(package + ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
require(permissions == expected, "Unexpected permissions")
if args.compat:
    require("android:debuggable" not in manifest and signature, "Check signing permission and debug flag")
    require(public == [("activity", "top.niunaijun.blackbox.CompatActivity", control)], "Unexpected release component")
    print("PASS: non-debuggable component, signature-only IPC, no lab entry, reviewed location permissions")
else:
    require(public == [("activity", activity, "android.permission.DUMP")], "Unexpected exported component")
    print("PASS: isolated package, network permissions only, DUMP entry, no native libs, probe and license")
