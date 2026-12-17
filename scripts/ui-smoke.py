#!/usr/bin/env python3
"""Exercise the real debug APK UI on an explicitly selected Android emulator.

Only synthetic probe data is used. No root, blanket permission grants, app-data
clears, real-phone actions, or production APK changes are performed. Evidence
includes screenshots, UI hierarchies, package permissions and logcat.
"""
from __future__ import annotations

import argparse
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import time
import traceback
import xml.etree.ElementTree as ET


APP = "com.clonebox.app"
PROBE = "com.clonebox.probe"
TEST_NAME = "CloneBox-UI-A"
LATITUDE, LONGITUDE = "31.230400", "121.473700"


class UiSmoke:
    def __init__(self, args: argparse.Namespace):
        self.args = args
        self.output = Path(args.output).resolve()
        self.output.mkdir(parents=True, exist_ok=True)
        self.adb = args.adb
        self.serial = args.serial
        self.verified_emulator = False
        self.report = {"scope": "Emulator UI and saved configuration; not Xiaomi device acceptance",
                       "serial": self.serial, "checks": [], "screenshots": [],
                       "probeRuntime": {"status": "not_requested"}}
        self.width, self.height = 1080, 2400
        self.launcher_dialogs = 0

    def command(self, *args: str, timeout: int = 40, check: bool = True,
                binary: bool = False) -> subprocess.CompletedProcess:
        result = subprocess.run([self.adb, "-s", self.serial, *map(str, args)],
                                capture_output=True, text=not binary, timeout=timeout)
        if check and result.returncode:
            message = result.stderr.decode(errors="replace") if binary else result.stderr
            raise RuntimeError(f"adb {' '.join(args[:4])} failed: {message.strip()}")
        return result

    def shell(self, *args: str, **kwargs) -> str:
        return self.command("shell", *args, **kwargs).stdout.strip()

    def save_report(self):
        (self.output / "result.json").write_text(
            json.dumps(self.report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")

    def check(self, name: str, passed: bool, detail: str):
        self.report["checks"].append({"name": name, "passed": passed, "detail": detail})
        self.save_report()
        print(f"{'PASS' if passed else 'FAIL'} {name}: {detail}", flush=True)
        if not passed:
            raise AssertionError(f"{name}: {detail}")

    def verify_emulator(self):
        if not re.fullmatch(r"emulator-\d+", self.serial):
            raise RuntimeError("Refusing to interact with a serial that is not an emulator.")
        qemu = self.shell("getprop", "ro.kernel.qemu")
        qemu_boot = self.shell("getprop", "ro.boot.qemu")
        if qemu != "1" and qemu_boot != "1":
            raise RuntimeError("Refusing device actions: selected device is not an Android emulator.")
        api = int(self.shell("getprop", "ro.build.version.sdk"))
        if api not in (34, 35, 37):
            raise RuntimeError(f"Expected Android 14/15/17 test emulator, got API {api}.")
        self.verified_emulator = True
        self.report["device"] = {
            "api": api, "model": self.shell("getprop", "ro.product.model"),
            "abi": self.shell("getprop", "ro.product.cpu.abi"),
            "fingerprint": self.shell("getprop", "ro.build.fingerprint")}
        size = re.findall(r"(\d+)x(\d+)", self.shell("wm", "size"))
        if size:
            self.width, self.height = map(int, size[-1])
        self.check("emulator_guard", True, f"Verified API {api}, {self.serial}; no real phone selected")

    def hierarchy(self) -> ET.Element:
        last_error = None
        for _ in range(3):
            try:
                self.command("shell", "uiautomator", "dump", "/sdcard/clonebox-ui-smoke.xml", timeout=25)
                raw = self.shell("cat", "/sdcard/clonebox-ui-smoke.xml")
                return ET.fromstring(raw)
            except (RuntimeError, ET.ParseError, subprocess.TimeoutExpired) as error:
                last_error = error
                time.sleep(1)
        raise RuntimeError(f"Cannot read UI hierarchy: {last_error}")

    @staticmethod
    def visible_text(tree: ET.Element) -> str:
        return "\n".join(" ".join((node.get("text", ""), node.get("content-desc", "")))
                         for node in tree.iter("node"))

    def capture(self, stage: str):
        stage = re.sub(r"[^a-zA-Z0-9_-]", "_", stage)
        directory = self.output / stage
        directory.mkdir(exist_ok=True)
        tree = self.hierarchy()
        ET.ElementTree(tree).write(directory / "hierarchy.xml", encoding="utf-8", xml_declaration=True)
        (directory / "visible-text.txt").write_text(self.visible_text(tree), encoding="utf-8")
        # The console captures only this synthetic emulator's displayed framebuffer.
        # Debug APKs also permit guest screenshots; release FLAG_SECURE is not changed.
        result = self.command("emu", "screenrecord", "screenshot", str(directory), check=False)
        (directory / "screenshot-console.txt").write_text(result.stdout + result.stderr, encoding="utf-8")
        images = list(directory.glob("*.png"))
        method = "emulator-console"
        if not images:
            image = self.command("exec-out", "screencap", "-p", binary=True).stdout
            if not image.startswith(b"\x89PNG\r\n\x1a\n"):
                raise RuntimeError("Device did not produce a PNG screenshot.")
            path = directory / "screen.png"
            path.write_bytes(image)
            images = [path]
            method = "debug-guest-screencap"
        self.report["screenshots"].append({"stage": stage, "method": method,
                                          "files": [str(p.relative_to(self.output)) for p in images]})
        self.save_report()
        return tree

    def find(self, names: list[str], tree: ET.Element | None = None,
             exact: bool = False, class_name: str | None = None):
        tree = tree if tree is not None else self.hierarchy()
        for name in names:
            candidates = []
            for node in tree.iter("node"):
                if node.get("enabled") == "false":
                    continue
                if class_name and node.get("class") != class_name:
                    continue
                values = (node.get("text", ""), node.get("content-desc", ""), node.get("resource-id", ""))
                if any(value == name if exact else name in value for value in values):
                    bounds = list(map(int, re.findall(r"\d+", node.get("bounds", ""))))
                    if len(bounds) == 4 and bounds[2] > bounds[0] and bounds[3] > bounds[1]:
                        candidates.append(node)
            if candidates:
                candidates.sort(key=lambda n: n.get("clickable") != "true")
                return candidates[0]
        return None

    def wait_for(self, names: list[str], timeout: int = 45, exact: bool = False):
        end = time.monotonic() + timeout
        last = ""
        while time.monotonic() < end:
            tree = self.hierarchy()
            last = self.visible_text(tree)
            # A busy, newly booted Pixel Launcher can put a system modal over the app.
            # Never dismiss an error from CloneBox, the probe, or any unrelated process.
            if "Pixel Launcher isn't responding" in last and self.launcher_dialogs < 2:
                dismiss = self.find(["Close app"], tree, exact=True)
                if dismiss is not None:
                    self.launcher_dialogs += 1
                    print("Closing unresponsive emulator launcher", flush=True)
                    self.tap_node(dismiss)
                    continue
            error = self.find(["操作未完成"], tree, exact=True)
            if error is not None:
                raise RuntimeError(f"Application reported failure: {last}")
            match = self.find(names, tree, exact=exact)
            if match is not None:
                return match
            time.sleep(1)
        raise TimeoutError(f"Expected one of {names}; last UI text: {last}")

    def tap_node(self, node):
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", node.get("bounds", "")))
        self.shell("input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))
        time.sleep(0.5)

    def tap(self, names: list[str], timeout: int = 25, exact: bool = False):
        self.tap_node(self.wait_for(names, timeout=timeout, exact=exact))

    def replace_text(self, node, text: str):
        if not re.fullmatch(r"[A-Za-z0-9_.-]+", text):
            raise ValueError("Smoke test text must be ASCII without shell metacharacters.")
        self.tap_node(node)
        self.shell("input", "keyevent", "KEYCODE_MOVE_END")
        count = min(120, len(node.get("text", "")) + 5)
        self.shell("input", "keyevent", *(["KEYCODE_DEL"] * count))
        self.shell("input", "text", text)

    def hide_keyboard(self):
        state = self.shell("dumpsys", "input_method")
        if "mInputShown=true" in state or "mIsInputViewShown=true" in state:
            self.shell("input", "keyevent", "KEYCODE_BACK")
            time.sleep(.5)

    def relaunch_home(self):
        self.shell("am", "force-stop", APP)
        self.shell("am", "start", "-W", "-n", f"{APP}/.MainActivity", timeout=45)
        self.wait_for(["添加分身"], timeout=60, exact=True)

    def open_new_card_map(self, name: str, stage: str):
        # Creation now returns to the home grid. Select this card's location row,
        # not its launch target or the shared map in the bottom navigation.
        label = f"修改 {name} 的位置"
        self.wait_for([label], timeout=60, exact=True)
        tree = self.capture(stage + "-home")
        row = self.find([label], tree, exact=True)
        card = self.persisted_clone(name)
        self.check(stage + "-system",
                   row is not None and self.find(["跟随系统"], tree, exact=True) is not None
                   and not card.get("address") and card.get("latitude") is None
                   and card.get("longitude") is None,
                   "A new clone follows the system without opening the map or saving a fixed point")
        self.tap_node(row)
        self.check_map(stage)

    def check_map(self, stage: str):
        self.wait_for(["我的位置"], timeout=90, exact=True)
        tree = self.capture(stage)
        # The action may be disabled until a point is selected. Inspect its label either way.
        labels = [node.get("text", "").strip() for node in tree.iter("node")]
        obsolete = ("手动输入", "选择分身", "应用到", "先选位置，再添加分身")
        self.check(stage, labels.count("应用地址") == 1 and not any(s.startswith(obsolete) for s in labels),
                   "One Apply address action, no manual input or clone selector")
        locate = self.find(["我的位置"], tree, exact=True)
        zoom = self.find(["放大地图"], tree, exact=True)
        icon = locate is not None and not locate.get("text") and locate.get("content-desc") == "我的位置"
        if icon and zoom is not None:
            left, _, right, bottom = map(int, re.findall(r"\d+", locate.get("bounds")))
            x1, top, x2, _ = map(int, re.findall(r"\d+", zoom.get("bounds")))
            icon = bottom <= top and left < x2 and right > x1
        self.check(stage + "-locate", icon,
                   "The icon-only location control is labelled for accessibility and above zoom when shown")

    def verify_map_gps(self, stage: str, latitude: str, longitude: str):
        # The only location input is the synthetic emulator console, never a phone or system setting.
        if not self.verified_emulator:
            raise RuntimeError("Only the test emulator may receive synthetic location samples")
        self.command("emu", "geo", "fix", longitude, latitude, "10", "8")
        self.tap(["我的位置"], exact=True)
        # A second map in the same session can still have the one-time permission.
        prompt = self.hierarchy()
        if self.find(["允许读取手机位置？"], prompt, exact=True) is not None:
            self.tap(["继续"], exact=True)
            allow = self.wait_for(["permission_allow_one_time_button", "Only this time"], timeout=20)
            self.capture(stage + "-consent")
            self.tap_node(allow)
        for _ in range(3):
            self.command("emu", "geo", "fix", longitude, latitude, "10", "8")
            time.sleep(1)
        # The icon can reappear after a timeout too. Wait for the selected point itself.
        def selected_point(tree):
            if self.find(["应用地址"], tree, exact=True) is None:
                return None
            axes = {}
            for node in tree.iter("node"):
                match = re.fullmatch(r"(纬度|经度)\s+(-?\d{1,3}\.\d{3})", node.get("content-desc", ""))
                if match and match[2] == node.get("text"):
                    axes[match[1]] = float(match[2])
            if (abs(axes.get("纬度", 999) - float(latitude)) <= 0.00051
                    and abs(axes.get("经度", 999) - float(longitude)) <= 0.00051):
                # The labels are rounded for display. Storage and probes use the full fix.
                return float(latitude), float(longitude)
            return None

        deadline = time.monotonic() + 20
        while time.monotonic() < deadline and selected_point(self.hierarchy()) is None:
            time.sleep(0.5)
        point = selected_point(self.capture(stage + "-location"))
        self.check(stage, point is not None,
                   "The synthetic foreground GPS fix is selected and ready to apply")
        return point

    def persisted_clone(self, name: str = TEST_NAME):
        raw = self.shell("run-as", APP, "cat", "files/clones.json")
        records = json.loads(raw)
        matching = [r for r in records if r.get("package") == PROBE and r.get("name") == name]
        if len(matching) != 1:
            raise RuntimeError("Expected one uniquely named synthetic probe clone.")
        (self.output / "synthetic-clones.json").write_text(raw + "\n", encoding="utf-8")
        return matching[0]

    @staticmethod
    def probe_matches(text: str, point: tuple[float, float]) -> bool:
        # Allow small differences between emulator GPS fixes and the requested test point.
        for source in ("GPS", "当前定位回调"):
            pair = re.search(rf"{source}:\s*(\d+\.\d+),\s*(\d+\.\d+)\s+mock=true", text)
            if not pair or any(abs(float(v)-expected) >= 0.00001 for v, expected in zip(pair.groups(), point)):
                return False
        return True

    def observe_probe(self, point: tuple[float, float]):
        try:
            self.tap([TEST_NAME], exact=True)
            self.wait_for(["当前定位回调:"], timeout=45)
            tree = self.capture("10-probe-runtime")
            text = self.visible_text(tree)
            coordinates_match = self.probe_matches(text, point)
            self.report["probeRuntime"] = {
                "status": "passed" if coordinates_match else "failed",
                "coordinatesObserved": coordinates_match,
                "detail": "Probe UI opened; compare screenshot and GPS callback with saved coordinates"}
            if self.args.require_probe and not coordinates_match:
                raise AssertionError("Probe UI did not show the configured coordinates.")
        except Exception as error:
            self.report["probeRuntime"] = {"status": "failed", "detail": str(error)}
            try:
                self.capture("10-probe-runtime-failure")
            except Exception:
                pass
            if self.args.require_probe:
                raise
        finally:
            self.save_report()

    def compare_clones(self, first: tuple[float, float]):
        """Verify location readings after switching from A to B and back to A."""
        if not self.verified_emulator:
            raise RuntimeError("Position checks require a verified emulator")
        other = "CloneBox-UI-B"
        self.relaunch_home()
        self.tap(["添加分身"], exact=True)
        self.tap(["选择 分身验收探针，com.clonebox.probe"], exact=True)
        self.wait_for(["创建"], exact=True)
        fields = [n for n in self.hierarchy().iter("node") if n.get("class") == "android.widget.EditText"]
        self.replace_text(fields[0], other)
        self.hide_keyboard()
        self.tap(["创建"], exact=True)
        self.open_new_card_map(other, "11-second-map")
        second = self.verify_map_gps("11-second-gps", "39.904200", "116.407400")
        self.tap(["应用地址"], exact=True)
        self.wait_for([other], timeout=60, exact=True)
        self.capture("12-two-clones")
        entries = json.loads(self.shell("run-as", APP, "cat", "files/clones.json"))
        users = {c["name"]: int(c["user"]) for c in entries if c["package"] == PROBE}
        self.check("separate_users", users[TEST_NAME] != users[other], "Two instances have separate virtual users")
        identities = {}
        for phase, key, name, coords in [("13", "A", TEST_NAME, first),
                                         ("14", "B", other, second),
                                         ("15", "A", TEST_NAME, first)]:
            self.relaunch_home()
            self.tap([name], exact=True)
            self.wait_for(["当前定位回调"], timeout=45)
            text = self.visible_text(self.capture(phase + "-probe-" + key))
            match = re.search(r"[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}", text)
            if not match:
                raise AssertionError("Probe did not report a profile identifier")
            identity = match.group()
            if key in identities:
                self.check("identity_after_restart", identity == identities[key], "First profile survives B and restart")
            identities[key] = identity
            self.check("position_" + phase, self.probe_matches(text, coords),
                       "GPS and current-location callback both match profile " + key)
        self.check("independent_identities", identities["A"] != identities["B"], "A and B have different private state")

    def run(self):
        self.verify_emulator()
        for apk in (self.args.app_apk, self.args.probe_apk):
            if not Path(apk).is_file():
                raise FileNotFoundError(apk)
            self.command("install", "-r", "-t", str(Path(apk).resolve()), timeout=90)
        self.relaunch_home()
        self.capture("01-home")
        self.check("launcher_ui", True, "Actual installed debug APK rendered its home screen")

        self.tap(["我的"], exact=True)
        self.tap(["权限设置"], exact=True)
        permissions = self.capture("02-permissions-initial")
        (self.output / "package-permissions-initial.txt").write_text(
            self.shell("dumpsys", "package", APP), encoding="utf-8")
        self.check("permission_settings",
                   all(self.find([label], permissions, exact=True) is not None
                       for label in ("分身定位", "地图定位")),
                   "Clone and map permissions are shown separately without granting either")

        self.relaunch_home()
        self.tap(["位置保护"], exact=True)
        self.check_map("03-map-overview")

        self.relaunch_home()
        self.tap(["添加分身"], exact=True)
        self.wait_for(["允许读取应用列表"], exact=True)
        tree = self.capture("05-picker-before-consent")
        self.check("installed_apps_consent_gate", self.find([PROBE], tree) is None,
                   "Probe app is not listed before the user opts in")
        self.tap(["允许读取应用列表"], exact=True)
        search = self.wait_for(["搜索应用名称或包名"])
        self.replace_text(search, PROBE)
        self.hide_keyboard()
        self.wait_for(["选择 分身验收探针，com.clonebox.probe"], exact=True)
        self.capture("06-picker-after-consent")
        self.tap(["选择 分身验收探针，com.clonebox.probe"], exact=True)
        self.wait_for(["创建"], exact=True)
        fields = [n for n in self.hierarchy().iter("node") if n.get("class") == "android.widget.EditText"]
        if len(fields) != 1:
            raise RuntimeError("Expected one clone-name field in the create dialog.")
        self.replace_text(fields[0], TEST_NAME)
        self.hide_keyboard()
        self.capture("07-create-dialog")
        self.tap(["创建"], exact=True)
        self.open_new_card_map(TEST_NAME, "08-clone-created")
        point = self.verify_map_gps("09-clone-gps", LATITUDE, LONGITUDE)
        draft = self.persisted_clone()
        self.check("gps_draft_is_not_persisted",
                   draft.get("latitude") is None and draft.get("longitude") is None,
                   "Previewing a point keeps the clone in system mode until Apply address")
        self.tap(["应用地址"], exact=True)
        self.wait_for(["添加分身", TEST_NAME], timeout=60)
        self.relaunch_home()
        self.wait_for([TEST_NAME], exact=True)
        self.capture("09-clone-saved-home")
        record = self.persisted_clone()
        self.check("clone_and_coordinates_persisted",
                   abs(float(record.get("latitude", 999)) - point[0]) < 0.00001
                   and abs(float(record.get("longitude", 999)) - point[1]) < 0.00001,
                   "Created the probe clone through the UI; saved coordinates survive process restart")
        self.observe_probe(point)
        if self.args.require_probe:
            self.compare_clones(point)

    def finish(self, error: Exception | None):
        self.report["uiResult"] = "failed" if error else "passed"
        if error:
            self.report["failure"] = str(error)
            (self.output / "failure-trace.txt").write_text(traceback.format_exc(), encoding="utf-8")
            if self.verified_emulator:
                try:
                    self.capture("99-failure")
                except Exception as evidence_error:
                    self.report["evidenceError"] = str(evidence_error)
        for name, args in {
            "logcat.txt": ("logcat", "-d", "-v", "threadtime"),
            "activity-state.txt": ("shell", "dumpsys", "activity", "activities"),
        }.items():
            if not self.verified_emulator:
                continue
            try:
                result = self.command(*args, check=False)
                (self.output / name).write_text(result.stdout + result.stderr, encoding="utf-8")
            except Exception:
                pass
        self.save_report()
        summary_path = os.environ.get("GITHUB_STEP_SUMMARY")
        if summary_path:
            with open(summary_path, "a", encoding="utf-8") as summary:
                summary.write(f"### Android emulator UI smoke\n\nUI result: **{self.report['uiResult']}**. "
                              f"Probe runtime observation: **{self.report['probeRuntime']['status']}**.\n\n")
                for result in self.report["checks"]:
                    summary.write(f"- {'PASS' if result['passed'] else 'FAIL'}: {result['name']}\n")
                summary.write("\nScreenshots, UI XML and logs are in the workflow artifact. "
                              "These results do not establish Xiaomi or third-party-app compatibility.\n")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True, help="Explicit emulator serial; real devices are refused")
    parser.add_argument("--adb", default=shutil.which("adb") or "adb")
    parser.add_argument("--app-apk", required=True)
    parser.add_argument("--probe-apk", required=True)
    parser.add_argument("--output", default="build/ui-smoke")
    parser.add_argument("--require-probe", action="store_true",
                        help="Also fail the job unless the cloned probe displays the selected coordinates")
    smoke = UiSmoke(parser.parse_args())
    try:
        smoke.run()
    except Exception as error:
        smoke.finish(error)
        print(f"UI smoke failed: {error}", file=sys.stderr, flush=True)
        return 1
    smoke.finish(None)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
