#!/usr/bin/env python3
"""Release emulator evidence. No physical phone, no force-stop in Quit verification."""
import argparse
import json
import pathlib
import re
import struct
import subprocess
import time
import xml.etree.ElementTree as ET

import ui as vrec_ui
from update_hero_contract import assert_neutral_update_hero, self_test as verify_update_hero_fixture


def adb(*args, binary=False):
    result = subprocess.run(["adb", *args], check=True, stdout=subprocess.PIPE, timeout=45)
    return result.stdout if binary else result.stdout.decode(errors="replace")


def write(out, name, data):
    p = pathlib.Path(out)
    p.mkdir(parents=True, exist_ok=True)
    (p / (name + ".json")).write_text(json.dumps(data, indent=2) + "\n")


def number(pattern, value):
    found = re.search(pattern, value, re.M)
    return int(found.group(1)) if found else None


def environment():
    return {"api": adb("shell", "getprop", "ro.build.version.sdk").strip(),
            "fingerprint": adb("shell", "getprop", "ro.build.fingerprint").strip(),
            "size": adb("shell", "wm", "size").strip(),
            "density": adb("shell", "wm", "density").strip(),
            "font_scale": adb("shell", "settings", "get", "system", "font_scale").strip()}


def start(pkg, out, name):
    result = adb("shell", "am", "start", "-W", "-n", pkg + "/.MainActivity")
    print(result, flush=True)
    if "Status: ok" not in result:
        raise RuntimeError("Activity launch failed")
    time.sleep(5)
    mem = adb("shell", "dumpsys", "meminfo", pkg)
    write(out, name, {**environment(), "launch_state": re.search(r"LaunchState: (\w+)", result).group(1)
                      if "LaunchState:" in result else None,
                      "total_ms": number(r"TotalTime:\s*(\d+)", result),
                      "wait_ms": number(r"WaitTime:\s*(\d+)", result),
                      "pss_kib_after_5s": number(r"TOTAL PSS:\s*(\d+)", mem),
                      "note": "Emulator observation, not an energy benchmark"})


def bounds(node):
    return tuple(map(int, re.findall(r"-?\d+", node.get("bounds", ""))))


def fits(rect, width, height):
    return len(rect) == 4 and 0 <= rect[0] < rect[2] <= width and 0 <= rect[1] < rect[3] <= height


def app_nodes(pkg):
    # Use the same fresh, ANR-aware UI dump as the actual tap/wait path.
    # In CI a separate raw dump found zero owned nodes even while ui.py
    # simultaneously located Record manually. Do not use two UI collectors.
    return [n for n in vrec_ui.nodes() if n.get("package") == pkg]


def matching(nodes, label):
    return [n for n in nodes if label in (n.get("text"), n.get("content-desc"))]


def tap(pkg, label):
    end = time.monotonic() + 20
    while time.monotonic() < end:
        nodes = matching(app_nodes(pkg), label)
        for n in nodes:
            rect = bounds(n)
            if len(rect) == 4 and rect[2] > rect[0] and rect[3] > rect[1]:
                adb("shell", "input", "tap", str((rect[0]+rect[2])//2), str((rect[1]+rect[3])//2))
                time.sleep(2)
                return
        time.sleep(1)
    raise RuntimeError("Missing actual app control: " + label)


def screen_evidence(nodes, png, labels):
    if png[:8] != b"\x89PNG\r\n\x1a\n" or len(png) < 24:
        raise RuntimeError("Invalid screenshot")
    width, height = struct.unpack(">II", png[16:24])
    if not nodes or not any(fits(bounds(n), width, height) for n in nodes):
        raise RuntimeError(f"No visible app-owned UI in screenshot ({len(nodes)} owned nodes, {width}x{height})")
    anchors = {}
    for label in labels:
        anchors[label] = sorted(set(bounds(n) for n in matching(nodes, label)
                                    if fits(bounds(n), width, height)))
        if not anchors[label]:
            raise RuntimeError("Missing or clipped UI anchor: " + label)
    return width, height, anchors


def capture(pkg, out, name, labels=()):
    # Telephony/launcher overlays and Compose layout can briefly replace the
    # accessibility tree. Take a fresh dump and screen together until the real
    # app screen is visible; never accept a stale or another app's screen.
    p = pathlib.Path(out)
    p.mkdir(parents=True, exist_ok=True)
    end = time.monotonic() + 45
    last = None
    png = b""
    while True:
        try:
            nodes = app_nodes(pkg)
            # Re-capture after the UI dump, so we don't pair the tree with an old frame.
            png = adb("exec-out", "screencap", "-p", binary=True)
            width, height, anchors = screen_evidence(nodes, png, labels)
            break
        except (ET.ParseError, RuntimeError, subprocess.CalledProcessError, subprocess.TimeoutExpired) as exc:
            last = exc
            if time.monotonic() >= end:
                if not png:
                    png = adb("exec-out", "screencap", "-p", binary=True)
                (p / (name + "-failure.png")).write_bytes(png)
                raise RuntimeError(f"{name}: {last}") from last
            time.sleep(1)
    (p / (name + ".png")).write_bytes(png)
    write(out, name, {**environment(), "width": width, "height": height, "anchors": anchors})


def lingering(pkg, activities, services):
    resumed = [s for s in activities.splitlines() if re.search(r"(?:topResumedActivity|mResumedActivity|ResumedActivity)\s*[:=]", s)]
    if not resumed:
        return ["No resumed activity evidence"]
    active = ["resumed app activity"] if any(pkg + "/" in s for s in resumed) else []
    active += sorted(set(re.findall(r"ServiceRecord\{[^}\n]*?\s(" + re.escape(pkg) + r"/[^\s}]+)", services)))
    return active


def helper_pids(processes):
    """The authenticated external recorder is not an app-owned ServiceRecord."""
    return [line.split()[1] for line in processes.splitlines()
            if re.match(r"^shell\s+\d+\s+", line) and "com.vrec.app.shell.Main" in line]


def quiet(pkg, out, name):
    def check():
        active = lingering(pkg, adb("shell", "dumpsys", "activity", "activities"),
                           adb("shell", "dumpsys", "activity", "services", pkg))
        if helper_pids(adb("shell", "ps", "-A", "-o", "USER,PID,ARGS")):
            active.append("shell recording helper")
        return active
    begin = time.monotonic()
    deadline = begin + 40
    while True:
        active = check()
        if not active:
            break
        if time.monotonic() > deadline:
            raise RuntimeError("Quit left running: " + ", ".join(active))
        time.sleep(2)
    elapsed = round(time.monotonic() - begin, 2)
    until = time.monotonic() + 15
    while time.monotonic() < until:
        active = check()
        if active:
            raise RuntimeError("Restart after Quit: " + ", ".join(active))
        time.sleep(2)
    write(out, name, {**environment(), "quiet_after_seconds": elapsed, "observed_quiet_seconds": 15,
                      "remaining_services": [], "shell_helper_running": False, "cached_process_may_remain": True})



def status_bar_contrast(raw, dark):
    """Actual Android system clock contrast, allowing translucent gray glyphs."""
    import struct
    if len(raw) < 12:
        raise ValueError("missing raw screenshot")
    width, height, fmt = struct.unpack_from("<III", raw)
    header = len(raw) - width * height * 4
    if not (100 <= width <= 4096 and 100 <= height <= 4096 and fmt in (1, 2, 5) and header in (12, 16)):
        raise ValueError("unexpected raw screenshot layout")
    # Android renders system glyphs with opacity; an accessible dark-gray
    # clock is not supposed to be pure black. Measure relative luminance
    # using WCAG contrast rather than requiring fixed RGB values.
    def channel(value):
        v = value / 255
        return v / 12.92 if v <= 0.04045 else ((v + 0.055) / 1.055) ** 2.4
    lut = tuple(channel(i) for i in range(256))
    def lum(offset):
        r, g, b = raw[offset:offset+3]
        if fmt == 5:  # BGRA_8888
            r, b = b, r
        return .2126 * lut[r] + .7152 * lut[g] + .0722 * lut[b]
    levels = sorted(lum(header + (y * width + x) * 4)
                    for y in range(height // 25) for x in range(width // 5))
    background = levels[len(levels) // 2]
    if dark:
        marks = sum((v + .05) / (background + .05) >= 4.5 for v in levels)
    else:
        marks = sum((background + .05) / (v + .05) >= 4.5 for v in levels)
    return (background <= .11 if dark else background >= .37) and marks >= max(25, width * height // 80000)



def assert_status_bar_contrast(dark, out, name):
    deadline = time.monotonic() + 20
    while time.monotonic() < deadline:
        if status_bar_contrast(adb("exec-out", "screencap", binary=True), dark):
            return
        time.sleep(1)
    pathlib.Path(out).mkdir(parents=True, exist_ok=True)
    (pathlib.Path(out) / (name + "-contrast-failure.png")).write_bytes(adb("exec-out", "screencap", "-p", binary=True))
    raise AssertionError("System status clock has insufficient contrast for " + ("dark" if dark else "light"))

def appearance(pkg, out, name, labels):
    # The CI emulator is dedicated to this test. Restore its settings even on failure.
    font = adb("shell", "settings", "get", "system", "font_scale").strip()
    night = adb("shell", "settings", "get", "secure", "ui_night_mode").strip()
    try:
        adb("shell", "cmd", "uimode", "night", "no")
        time.sleep(3)
        assert_status_bar_contrast(False, out, name + "-light")
        capture(pkg, out, name.replace("-dark-large", "-light"), labels)
        adb("shell", "cmd", "uimode", "night", "yes")
        adb("shell", "settings", "put", "system", "font_scale", "1.3")
        time.sleep(4)
        assert_status_bar_contrast(True, out, name + "-dark")
        capture(pkg, out, name, labels)
        if name == "updater-page-dark-large":
            assert_neutral_update_hero(adb("exec-out", "screencap", binary=True), app_nodes(pkg))
    finally:
        if font == "null":
            adb("shell", "settings", "delete", "system", "font_scale")
        else:
            adb("shell", "settings", "put", "system", "font_scale", font)
        adb("shell", "cmd", "uimode", "night", {"0": "auto", "1": "no", "2": "yes", "3": "custom"}.get(night, "auto"))
        time.sleep(3)


def self_test():
    verify_update_hero_fixture()
    def fixture(bg, ink):
        width, height = 300, 500
        pixels = bytearray(bytes((bg,bg,bg,255)) * (width * height))
        for y in range(3, 13):
            for x in range(3, 23):
                start = (y * width + x) * 4
                pixels[start:start+4] = bytes((ink,ink,ink,255))
        return struct.pack("<IIII", width, height, 1, 0) + pixels
    assert status_bar_contrast(fixture(16, 245), True)
    assert status_bar_contrast(fixture(245, 16), False)
    assert status_bar_contrast(fixture(249, 100), False)
    assert not status_bar_contrast(fixture(249, 160), False)
    assert not status_bar_contrast(fixture(16, 16), True)
    assert not status_bar_contrast(fixture(245, 245), False)
    assert fits((0, 0, 10, 10), 10, 10)
    assert not fits((0, 0, 11, 10), 10, 10)
    assert number(r"TOTAL PSS:\s*(\d+)", "TOTAL PSS: 123 TOTAL RSS: 9") == 123
    assert number(r"TotalTime:\s*(\d+)", "Status: ok") is None
    a = "topResumedActivity=ActivityRecord{abc u0 com.example/.MainActivity}"
    assert lingering("com.example", a, "") == ["resumed app activity"]
    assert lingering("com.example", a.replace("com.example", "other"), "") == []
    assert lingering("com.example", a.replace("com.example", "other"),
                     "* ServiceRecord{123 u0 com.example/.LinkService}") == ["com.example/.LinkService"]
    assert lingering("com.example", "", "") == ["No resumed activity evidence"]
    png = b"\x89PNG\r\n\x1a\n" + bytes(8) + struct.pack(">II", 100, 200)
    node = ET.fromstring('<node text="Quit" bounds="[10,20][80,100]"/>')
    assert screen_evidence([node], png, ["Quit"])[2]["Quit"] == [(10, 20, 80, 100)]
    for invalid_nodes, labels in [([], ["Quit"]), ([node], ["Record"])]:
        try:
            screen_evidence(invalid_nodes, png, labels)
        except RuntimeError:
            pass
        else:
            raise AssertionError("Unowned or missing UI anchor was accepted")
    from unittest.mock import patch
    foreign = ET.fromstring('<node package="dialer" text="Quit"/>')
    own = ET.fromstring('<node package="com.vrec.app" text="Quit"/>')
    with patch.object(vrec_ui, "nodes", return_value=[foreign, own]) as collect:
        assert app_nodes("com.vrec.app") == [own]
        collect.assert_called_once()
    assert helper_pids("shell 42 app_process / com.vrec.app.shell.Main 28473\nroot 43 com.vrec.app.shell.Main") == ["42"]
    assert helper_pids("shell 87 unrelated\nroot 43 com.vrec.app.shell.Main") == []
    print("Reliability parser checks passed")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("action", choices=["start", "screen", "tap", "quiet", "appearance", "self-test"])
    parser.add_argument("pkg", nargs="?")
    parser.add_argument("out", nargs="?")
    parser.add_argument("name", nargs="?")
    parser.add_argument("labels", nargs="*")
    args = parser.parse_args()
    if args.action == "self-test":
        self_test()
    elif args.action == "tap":
        tap(args.pkg, args.out)
    elif args.action == "start":
        start(args.pkg, args.out, args.name)
    elif args.action == "appearance":
        appearance(args.pkg, args.out, args.name, args.labels)
    elif args.action == "screen":
        capture(args.pkg, args.out, args.name, args.labels)
    else:
        quiet(args.pkg, args.out, args.name)
