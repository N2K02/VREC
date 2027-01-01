#!/usr/bin/env python3
"""Signed emulator's ordinary local backup entry point; synthetic fixture only."""
import sys
import time
import ui

PKG = "com.vrec.app"
DOCS = {"com.android.documentsui", "com.google.android.documentsui"}
FIXTURE = "SyntheticVrecTest2027"

def password_fields(found):
    return sorted([n for n in found if n.get("package") == PKG
                   and n.get("class") == "android.widget.EditText"
                   and n.get("enabled") != "false"],
                  key=lambda n: int(n.get("bounds").split(",")[1].split("]")[0]))

def document_save(found):
    return next((n for n in found if n.get("package") in DOCS and
                 (n.get("text") or n.get("content-desc") or "").lower() == "save"
                 and n.get("enabled") != "false"), None)

def wait_for(find, timeout=45):
    deadline=time.monotonic()+timeout
    while time.monotonic()<deadline:
        value=find(ui.nodes())
        if value: return value
        time.sleep(1)
    raise AssertionError("Expected backup UI not found")

def self_test():
    import xml.etree.ElementTree as ET
    field=ET.fromstring('<node package="com.vrec.app" class="android.widget.EditText" bounds="[0,100][400,150]"/>')
    fake=ET.fromstring('<node package="com.example.fake" class="android.widget.EditText" bounds="[0,1][400,99]"/>')
    doc=ET.fromstring('<node package="com.google.android.documentsui" text="SAVE"/>')
    wrong=ET.fromstring('<node package="com.example.fake" text="Save"/>')
    assert password_fields([fake,field])==[field]
    assert document_save([wrong,doc]) is doc
    assert document_save([wrong]) is None

def main():
    self_test()
    if "--self-test" in sys.argv: return
    assert ui.adb("shell","getprop","ro.kernel.qemu").strip()=="1", "Synthetic backup test requires emulator"
    # Called after actual synthetic SIM recording was saved, settings page open.
    fields=wait_for(lambda ns: (fs if len(fs:=password_fields(ns))==2 else None))
    for field in fields:
        ui.tap(field)
        ui.adb("shell","input","text",FIXTURE)
    # Dismiss keyboard if still covering the dialog button. Back to hide IME,
    # not back from an already-hidden dialog.
    button=wait_for(lambda ns: next((n for n in ui.matching(ns,"Choose location")
                                    if n.get("enabled")!="false"),None),15)
    ui.tap(button)
    ui.tap(wait_for(document_save,40))
    wait_for(lambda ns: next((n for n in ns if n.get("package")==PKG and
                             "Encrypted backup saved" in (n.get("text") or "")),None),60)
    print("PASS: signed VREC created encrypted local backup using real Android picker")

if __name__=="__main__": main()
