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


def main():
    action, words = sys.argv[1], sys.argv[2] if len(sys.argv) > 2 else ""
    if action == "show":
        print("\n".join(filter(None, map(label, nodes()))))
        return 0
    deadline = time.time() + float(sys.argv[3] if len(sys.argv) > 3 else 20)
    while True:
        hits = find(words)
        if hits:
            if action == "tap":
                tap(hits[-1])
            return 0
        if time.time() > deadline:
            print(f"Not on screen: {words}\n" + "\n".join(filter(None, map(label, nodes()))), file=sys.stderr)
            return 1
        if action == "tap":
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
    print("App-owned UI selection checks passed")


if __name__ == "__main__":
    if sys.argv[1] == "self-test":
        self_test()
    else:
        sys.exit(main())
