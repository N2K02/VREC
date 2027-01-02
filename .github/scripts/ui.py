#!/usr/bin/env python3
"""Finds things on the emulator's screen by their text: tap it, wait for it, or print all of it."""
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET


def adb(*args):
    return subprocess.run(["adb", *args], capture_output=True, text=True).stdout


def nodes():
    for _ in range(4):
        adb("shell", "rm", "-f", "/sdcard/ui.xml")
        adb("shell", "uiautomator dump /sdcard/ui.xml")
        text = adb("exec-out", "cat", "/sdcard/ui.xml")
        try:
            found = list(ET.fromstring(text).iter("node"))
        except ET.ParseError:
            time.sleep(1)
            continue
        if not another_app_is_slow(found):
            return found
    return []


def another_app_is_slow(found):
    """Android's own launcher can hang on a busy emulator, and its message covers VREC."""
    message = next((n.get("text") for n in found if "isn't responding" in (n.get("text") or "")), "")
    answer = next((n for n in found if n.get("text") == "Wait"), None)
    if not message or message.lower().startswith("vrec") or answer is None:
        return False
    tap(answer)
    time.sleep(2)
    return True


def tap(node):
    left, top, right, bottom = map(int, re.findall(r"\d+", node.get("bounds")))
    adb("shell", f"input tap {(left + right) // 2} {(top + bottom) // 2}")


def label(node):
    return " ".join(filter(None, [node.get("text"), node.get("content-desc")]))


def find(words):
    return matching(nodes(), words)


def matching(found, words):
    owned = [n for n in found if n.get("package") == "com.vrec.app"]
    exact = [n for n in owned if words in (n.get("text"), n.get("content-desc"))]
    # Never let a description such as "Quitting" substitute for the actual Quit control.
    if words == "Quit":
        return [n for n in exact if n.get("enabled") != "false"]
    return exact or [n for n in owned if words.lower() in label(n).lower()]


def sheet_action(found, target):
    # A system dialog can consume Back while the sheet behind it remains open.
    # Never send Back while any ANR dialog is visible, especially VRec's own.
    anr = next((n.get("text") for n in found if "isn't responding" in (n.get("text") or "")), "")
    if anr:
        return "app-anr" if anr.lower().startswith("vrec") else "wait"
    owned = [n for n in found if n.get("package") == "com.vrec.app"]
    def exact(words):
        return any(words in (n.get("text"), n.get("content-desc")) for n in owned)
    if exact("Close sheet"):
        return "back"
    return "done" if exact(target) else "wait"


def dismiss_sheet(target, seconds):
    deadline = time.monotonic() + seconds
    backs = 0
    while True:
        found = nodes()
        action = sheet_action(found, target)
        if action == "done":
            return 0
        if action == "app-anr":
            print("VRec isn't responding while closing its details", file=sys.stderr)
            return 1
        if action == "back" and backs < 4:
            adb("shell", "input", "keyevent", "KEYCODE_BACK")
            backs += 1
        if time.monotonic() >= deadline:
            print(f"Sheet not dismissed to {target} after {backs} Back actions:\n" +
                  "\n".join(filter(None, map(label, found))), file=sys.stderr)
            return 1
        time.sleep(2)


def main():
    action, words = sys.argv[1], sys.argv[2] if len(sys.argv) > 2 else ""
    if action == "show":
        print("\n".join(filter(None, map(label, nodes()))))
        return 0
    if action == "dismiss-sheet":
        return dismiss_sheet(words, float(sys.argv[3] if len(sys.argv) > 3 else 45))
    deadline = time.time() + float(sys.argv[3] if len(sys.argv) > 3 else 20)
    while True:
        hits = find(words)
        if hits:
            if action in ("tap", "tap-first"):
                tap(hits[0] if action == "tap-first" else hits[-1])
            return 0
        if time.time() > deadline:
            print(f"Not on screen: {words}\n" + "\n".join(filter(None, map(label, nodes()))), file=sys.stderr)
            return 1
        if action in ("tap","tap-first"):
            width, height = map(int, re.findall(r"(\d+)x(\d+)", adb("shell", "wm size"))[-1])
            adb("shell", f"input swipe {width // 2} {height * 7 // 10} {width // 2} {height * 5 // 10} 400")
        time.sleep(1)


def self_test():
    wrong = ET.fromstring('<node package="com.android.dialer" text="Quit"/>')
    right = ET.fromstring('<node package="com.vrec.app" text="Quit"/>')
    assert matching([wrong], "Quit") == []
    assert matching([wrong, right], "Quit") == [right]
    assert matching([ET.fromstring('<node package="com.vrec.app" text="Quitting"/>')], "Quit") == []
    assert matching([ET.fromstring('<node package="com.vrec.app" text="Quit" enabled="false"/>')], "Quit") == []
    assert matching([right], "qui") == [right]
    # Reproduce the observed CI failure: Pixel Launcher ANR obscures a sheet;
    # the first usable Back may only collapse it, then the real library appears.
    from unittest.mock import patch
    launcher = ET.fromstring('<node package="android" text="Pixel Launcher isn\'t responding"/>')
    app_anr = ET.fromstring('<node package="android" text="VRec isn\'t responding"/>')
    scrim = ET.fromstring('<node package="com.vrec.app" content-desc="Close sheet"/>')
    library = ET.fromstring('<node package="com.vrec.app" content-desc="More recording options"/>')
    fake_library = ET.fromstring('<node package="com.example.other" content-desc="More recording options"/>')
    assert sheet_action([launcher, scrim], "More recording options") == "wait"
    assert sheet_action([app_anr, scrim], "More recording options") == "app-anr"
    assert sheet_action([fake_library], "More recording options") == "wait"
    assert sheet_action([scrim, library], "More recording options") == "back"
    with patch(__name__ + ".nodes", side_effect=[[launcher, scrim], [scrim], [scrim], [library]]), \
         patch(__name__ + ".adb") as event, patch(__name__ + ".time.sleep"):
        assert dismiss_sheet("More recording options", 45) == 0
        assert event.call_count == 2
        assert all(call.args == ("shell", "input", "keyevent", "KEYCODE_BACK") for call in event.call_args_list)
    with patch(__name__ + ".nodes", return_value=[library]), patch(__name__ + ".adb") as event:
        assert dismiss_sheet("More recording options", 45) == 0
        event.assert_not_called()
    with patch(__name__ + ".nodes", return_value=[app_anr, scrim]), patch(__name__ + ".adb") as event, patch(__name__ + ".sys.stderr"):
        assert dismiss_sheet("More recording options", 45) == 1
        event.assert_not_called()
    with patch(__name__ + ".nodes", return_value=[fake_library]), patch(__name__ + ".adb") as event, \
         patch(__name__ + ".time.monotonic", side_effect=[0, 46]), patch(__name__ + ".sys.stderr"):
        assert dismiss_sheet("More recording options", 45) == 1
        event.assert_not_called()
    print("App-owned UI selection and sheet dismissal checks passed")


if __name__ == "__main__":
    if sys.argv[1] == "self-test":
        self_test()
    else:
        sys.exit(main())
