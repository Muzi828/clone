#!/usr/bin/env python3
"""Verify signed release startup or a real in-app update on an API 34/37 emulator.

In update mode, adb installs only the temporary code-2 baseline. CloneBox then
downloads the newer APK and uses Android's permission and confirmation UI. In
launch-only mode, adb installs the original source release and no update is done.
Release FLAG_SECURE remains enabled. UI XML and PackageManager state are the
authoritative evidence; a protected guest screenshot may legitimately be blank.
"""
from __future__ import annotations

import argparse
from datetime import datetime, timezone
import importlib.util
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import time
import traceback
import urllib.parse
import urllib.request


_spec = importlib.util.spec_from_file_location("clonebox_ui_smoke", Path(__file__).with_name("ui-smoke.py"))
_ui = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(_ui)
APP = "com.clonebox.app"
REPO = "Muzi828/clone"


def public_json(url: str):
    request = urllib.request.Request(url, headers={
        "User-Agent": "CloneBox-Update-Smoke/1.0", "Accept": "application/vnd.github+json"})
    with urllib.request.urlopen(request, timeout=40) as response:
        raw = response.read(1024 * 1024 + 1)
    if len(raw) > 1024 * 1024:
        raise RuntimeError("Public release metadata exceeds the size limit")
    return json.loads(raw)


def published_target(expected_tag: str = "") -> dict:
    api = f"https://api.github.com/repos/{REPO}/releases"
    releases = ([public_json(api + "/tags/" + urllib.parse.quote(expected_tag, safe=""))]
                if expected_tag else public_json(api + "?per_page=30"))
    candidates = []
    for release in releases:
        if release.get("draft"):
            continue
        assets = {item.get("name"): item for item in release.get("assets", [])}
        if "CloneBox-preview.apk" not in assets or "build-info.json" not in assets:
            continue
        url = assets["build-info.json"].get("browser_download_url", "")
        if not url.startswith(f"https://github.com/{REPO}/releases/download/"):
            raise RuntimeError("Unexpected release metadata URL")
        info = public_json(url)
        code = info.get("versionCode")
        name = info.get("versionName")
        if not isinstance(code, int) or code < 3 or not isinstance(name, str):
            continue
        candidates.append({"tag": release["tag_name"], "versionCode": code,
                           "versionName": name, "url": release["html_url"],
                           "commit": info.get("commit"),
                           "apkAsset": assets["CloneBox-preview.apk"]["browser_download_url"]})
    if not candidates:
        raise RuntimeError("Publish v0.1.0-preview.3/code 3 or a newer complete release before running this test")
    return max(candidates, key=lambda item: item["versionCode"])


class UpdateSmoke(_ui.UiSmoke):
    def __init__(self, args):
        super().__init__(args)
        self.report = {"scope": f"Same-certificate release in-app update on API {args.api_level} emulator",
                       "requestedApi": args.api_level,
                       "launchOnly": args.launch_only,
                       "serial": self.serial, "checks": [], "screenshots": [], "timeline": [],
                       "productionProtection": "FLAG_SECURE is preserved; XML and package state are authoritative"}
        self.last_progress = None
        self.install_confirmed = False
        self.source_permission_visits = 0
        if args.launch_only:
            self.report["scope"] = f"Original signed release cold startup on API {args.api_level} emulator"

    def event(self, name: str, **details):
        self.report["timeline"].append({"time": datetime.now(timezone.utc).isoformat(),
                                        "event": name, **details})
        self.save_report()
        print(name, flush=True)

    def capture(self, stage: str):
        tree = super().capture(stage)
        entry = self.report["screenshots"][-1]
        if entry["method"] == "debug-guest-screencap":
            entry["method"] = "guest-screencap-secure-content-may-be-blank"
        self.save_report()
        return tree

    def package_state(self, stage: str | None = None) -> dict:
        dump = self.shell("dumpsys", "package", APP)
        patterns = {"versionCode": r"\bversionCode=(\d+)", "versionName": r"\bversionName=([^\r\n]+)",
                    "uid": r"\b(?:userId|appId)=(\d+)", "firstInstallTime": r"\bfirstInstallTime=([^\r\n]+)",
                    "lastUpdateTime": r"\blastUpdateTime=([^\r\n]+)"}
        state = {}
        for key, pattern in patterns.items():
            match = re.search(pattern, dump)
            if not match:
                raise RuntimeError(f"Missing PackageManager field: {key}")
            state[key] = int(match.group(1)) if key in ("versionCode", "uid") else match.group(1).strip()
        flags = re.search(r"\bpkgFlags=\[([^\]]*)\]", dump) or re.search(r"(?m)^\s*flags=\[([^\]]*)\]", dump)
        if flags is None:
            raise RuntimeError("Missing PackageManager application flags")
        state["debuggable"] = "DEBUGGABLE" in flags.group(1).split()
        if stage:
            (self.output / f"{stage}-package.txt").write_text(dump, encoding="utf-8")
            (self.output / f"{stage}-version.json").write_text(json.dumps(state, indent=2) + "\n", encoding="utf-8")
        return state

    def update_page(self):
        self.tap(["我的"], exact=True)
        self.tap(["检查更新"], exact=True)

    def wait_download(self):
        deadline = time.monotonic() + 240
        while time.monotonic() < deadline:
            tree = self.hierarchy()
            text = self.visible_text(tree)
            if text != self.last_progress:
                self.event("download_ui", text=text)
                self.last_progress = text
            if self.find(["安装更新"], tree, exact=True) is not None:
                return
            if any(error in text for error in ("下载失败", "校验失败", "更新失败", "操作未完成")):
                raise RuntimeError("Updater error: " + text)
            time.sleep(1)
        raise TimeoutError("Download/verification did not reach the install button within 240 seconds")

    def allow_own_unknown_source(self, tree):
        # The device is a verified synthetic emulator. Still require Android's
        # permission page to name this exact package before changing its switch.
        if not any(n.get("package") == "com.android.settings" for n in tree.iter("node")):
            raise RuntimeError("Unknown-source permission control is not owned by Android Settings")
        activity = self.shell("dumpsys", "activity", "activities")
        switches = [n for n in tree.iter("node") if n.get("checkable") == "true"
                    and n.get("enabled") != "false"]
        if len(switches) != 1:
            raise RuntimeError("Expected exactly one per-app unknown-source switch")
        exact_name = self.find(["分身空间", "分身空间 · 测试版"], tree, exact=True) is not None
        source_settings = re.search(
            r"(?m)^.*(?:topResumedActivity|mResumedActivity)\s*[=:].*com\.android\.settings/[^\r\n]*"
            r"(?:ManageExternalSourcesActivity|ExternalSourcesDetails|InstallUnknownApps)", activity)
        explicit_package = "package:" + APP in activity
        if not explicit_package and not (source_settings and exact_name):
            raise RuntimeError("Cannot establish that unknown-source settings target CloneBox")
        self.event("unknown_source_identity_verified", method=("explicit_package_uri" if explicit_package
                   else "foreground_source_settings_exact_app_name_single_switch"))
        if self.source_permission_visits >= 2:
            raise RuntimeError("Unknown-source settings keep returning after normal permission grant")
        self.source_permission_visits += 1
        self.capture("05-unknown-source-before")
        if switches[0].get("checked") != "true":
            self.tap_node(switches[0])
        after = self.capture("06-unknown-source-allowed")
        if not any(n.get("checkable") == "true" and n.get("checked") == "true" for n in after.iter("node")):
            raise RuntimeError("Unknown-source permission switch did not become enabled")
        self.event("normal_unknown_source_permission", package=APP)
        self.shell("input", "keyevent", "KEYCODE_BACK")

    def install_through_system_ui(self, expected: dict):
        self.tap(["安装更新"], exact=True)
        deadline = time.monotonic() + 180
        last_relaunch = time.monotonic()
        while time.monotonic() < deadline:
            state = self.package_state()
            if state["versionCode"] >= expected["versionCode"]:
                if not self.install_confirmed:
                    raise RuntimeError("Package changed before a system install confirmation was observed")
                return state
            tree = self.hierarchy()
            text = self.visible_text(tree)
            if "Allow from this source" in text or "允许来自此来源" in text or "允许此来源" in text:
                self.allow_own_unknown_source(tree)
                last_relaunch = time.monotonic()
                continue
            installer_packages = {"com.google.android.packageinstaller", "com.android.packageinstaller",
                                  "com.android.permissioncontroller", "com.google.android.permissioncontroller"}
            installer = any(n.get("package") in installer_packages for n in tree.iter("node"))
            if installer:
                if "App not installed" in text or "应用未安装" in text or "无法安装" in text:
                    raise RuntimeError("Android Package Installer rejected the upgrade: " + text)
                confirm = self.find(["Update", "Install", "UPDATE", "INSTALL", "更新", "安装"], tree, exact=True)
                if confirm is not None and not self.install_confirmed:
                    self.capture("07-system-update-confirmation")
                    self.tap_node(confirm)
                    self.install_confirmed = True
                    self.event("system_update_confirmed")
                    continue
                settings = self.find(["Settings", "SETTINGS", "设置"], tree, exact=True)
                if settings is not None and not self.install_confirmed:
                    self.capture("05-system-source-warning")
                    self.tap_node(settings)
                    continue
            # Some devices return to the updater before preparing the install
            # intent. Use its explicit retry control, never adb install/appops.
            retry = self.find(["安装更新"], tree, exact=True)
            if retry is not None and not self.install_confirmed and time.monotonic() - last_relaunch > 8:
                self.tap_node(retry)
                last_relaunch = time.monotonic()
            time.sleep(1)
        raise TimeoutError("System installer did not complete the expected in-app upgrade within 180 seconds")

    def run(self):
        self.verify_emulator()
        self.check("requested_api", self.report["device"]["api"] == self.args.api_level,
                   f"Verified the requested API {self.args.api_level} on an isolated emulator")
        if self.shell("pm", "path", APP, check=False).startswith("package:"):
            raise RuntimeError("Use a fresh emulator; refusing to replace an existing application baseline")
        expected = None if self.args.launch_only else published_target(self.args.expected_tag)
        if expected is not None:
            self.report["publishedTarget"] = expected
        self.save_report()
        baseline = Path(self.args.baseline_apk).resolve()
        if not baseline.is_file():
            raise FileNotFoundError(baseline)
        # This is the sole adb APK installation in the entire test.
        self.command("install", str(baseline), timeout=90)
        before = self.package_state("baseline")
        self.report["baseline"] = before
        if self.args.launch_only:
            self.run_launch_only(before)
            return
        self.check("signed_release_baseline", before["versionCode"] == 2
                   and before["versionName"] == "0.1.0-preview.2" and not before["debuggable"],
                   "Installed the temporary release-signed, non-debuggable code-2 baseline")
        self.relaunch_home()
        self.capture("01-baseline-home")
        self.update_page()
        self.wait_for(["下载更新"], timeout=120, exact=True)
        self.capture("02-update-available")
        self.check("in_app_update_discovery", True, "My page opened the updater and offered a newer release")
        self.tap(["下载更新"], exact=True)
        self.event("in_app_download_started")
        self.capture("03-download-start")
        self.wait_download()
        self.capture("04-download-verified")
        self.check("download_and_verification", self.package_state()["versionCode"] == 2,
                   "App completed download/verification and offered install while code 2 remained installed")
        self.install_through_system_ui(expected)
        after = self.package_state("upgraded")
        self.report["upgraded"] = after
        self.check("actual_version_upgrade", after["versionCode"] == expected["versionCode"]
                   and after["versionName"] == expected["versionName"] and not after["debuggable"],
                   f"PackageManager reports published {expected['versionName']} / code {expected['versionCode']}")
        self.check("in_place_update", before["uid"] == after["uid"]
                   and before["firstInstallTime"] == after["firstInstallTime"],
                   "UID and firstInstallTime survived Android's confirmed update; no uninstall or replacement adb install")
        self.relaunch_home()
        self.capture("08-upgraded-home")
        self.check("reopen_after_update", True, "Updated release opened its real home screen after process restart")
        self.update_page()
        self.wait_for(["已是最新版本"], timeout=120)
        self.capture("09-already-current")
        self.check("already_latest", True, "Reopened updater reports 已是最新版本")

    def assert_live_process(self, stage: str, expected_pid: str | None = None):
        pid = self.shell("pidof", APP, check=False).strip()
        crashes = self.command("logcat", "-b", "crash", "-d", "-v", "threadtime", check=False)
        crash_text = crashes.stdout + crashes.stderr
        (self.output / f"{stage}-crash-log.txt").write_text(crash_text, encoding="utf-8")
        self.check(stage + "_process_alive", bool(re.fullmatch(r"\d+", pid))
                   and (expected_pid is None or pid == expected_pid),
                   f"Main process remains alive with PID {pid or 'missing'}")
        self.check(stage + "_no_crash", APP not in crash_text,
                   "Android crash buffer has no CloneBox Java or native crash")
        return pid

    def run_launch_only(self, installed: dict):
        build_path = self.output / "baseline-build.json"
        build = json.loads(build_path.read_text(encoding="utf-8"))
        self.report["testedBuild"] = build
        self.check("signed_source_release", installed["versionCode"] == build["versionCode"]
                   and installed["versionName"] == build["versionName"] and not installed["debuggable"],
                   f"Installed unmodified source version {installed['versionName']} / code {installed['versionCode']}")
        for attempt in (1, 2):
            stage = f"launch-{attempt}"
            self.relaunch_home()
            self.capture(stage + "-home")
            pid = self.assert_live_process(stage + "-home")
            self.check(stage + "_home", True, "Cold start reached the real CloneBox home screen")
            self.update_page()
            version_label = self.wait_for(["当前版本"], timeout=60)
            self.check(stage + "_version_page", installed["versionName"] in version_label.get("text", ""),
                       "My page opened the updater and displayed the installed release version")
            self.capture(stage + "-update")
            time.sleep(3)
            self.assert_live_process(stage + "-update", expected_pid=pid)
            self.event("cold_launch_verified", attempt=attempt, pid=pid)

    def finish(self, error):
        self.report["result"] = "failed" if error else "passed"
        if error:
            self.report["failure"] = str(error)
            (self.output / "failure-trace.txt").write_text(traceback.format_exc(), encoding="utf-8")
        if self.verified_emulator:
            if error:
                try:
                    self.capture("99-failure")
                except Exception as capture_error:
                    self.report["evidenceError"] = str(capture_error)
            for filename, args in {
                "logcat.txt": ("logcat", "-d", "-v", "threadtime"),
                "crash-log.txt": ("logcat", "-b", "crash", "-d", "-v", "threadtime"),
                "activity-state.txt": ("shell", "dumpsys", "activity", "activities"),
                "window-state.txt": ("shell", "dumpsys", "window", "windows"),
            }.items():
                try:
                    result = self.command(*args, check=False)
                    (self.output / filename).write_text(result.stdout + result.stderr, encoding="utf-8")
                except Exception:
                    pass
        self.save_report()
        if os.environ.get("GITHUB_STEP_SUMMARY"):
            with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as summary:
                summary.write(f"### {self.report['scope']}\n\nResult: **{self.report['result']}**.\n\n")
                for check in self.report["checks"]:
                    summary.write(f"- {'PASS' if check['passed'] else 'FAIL'}: {check['name']}\n")
                summary.write("\nEvidence contains no APK or signing key. Release screenshot protection remains enabled.\n")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--api-level", type=int, choices=(34, 37), default=34)
    parser.add_argument("--launch-only", action="store_true",
                        help="Test original signed release startup twice without downloading or installing an update")
    parser.add_argument("--adb", default=shutil.which("adb") or "adb")
    parser.add_argument("--baseline-apk", required=True)
    parser.add_argument("--expected-tag", default="", help="Optional exact public release tag; default is highest published code >= 3")
    parser.add_argument("--output", default="build/update-smoke")
    smoke = UpdateSmoke(parser.parse_args())
    try:
        smoke.run()
    except Exception as error:
        smoke.finish(error)
        print(f"Update smoke failed: {error}", file=sys.stderr, flush=True)
        return 1
    smoke.finish(None)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
