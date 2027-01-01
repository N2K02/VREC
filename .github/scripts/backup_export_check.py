#!/usr/bin/env python3
"""Signed emulator's ordinary local backup entry point; synthetic fixture only."""
import re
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

def fresh_field(found, index, focused=False):
    fields=password_fields(found)
    if len(fields)!=2:
        return None
    field=fields[index]
    return field if not focused or field.get("focused")=="true" else None

def choose_location(found):
    return next((n for n in ui.matching(found,"Choose location")
                 if n.get("enabled")!="false"),None)

def keyboard_shown(dump):
    return re.search(r"\bmInputShown=true\b",dump) is not None

def document_save(found):
    return next((n for n in found if n.get("package") in DOCS and
                 (n.get("text") or n.get("content-desc") or "").lower() == "save"
                 and n.get("enabled") != "false"), None)

def wait_for(find, timeout=45):
    deadline=time.monotonic()+timeout
    while time.monotonic()<deadline:
        value=find(ui.nodes())
        if value is not None: return value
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
    # The keyboard resizes the dialog; reacquire the second field from a new
    # tree, never reuse its earlier bounds or accept focus on a different node.
    first=ET.fromstring('<node package="com.vrec.app" class="android.widget.EditText" bounds="[0,20][400,70]" focused="true"/>')
    moved=ET.fromstring('<node package="com.vrec.app" class="android.widget.EditText" bounds="[0,90][400,140]" focused="false"/>')
    assert fresh_field([moved,first],1) is moved
    assert fresh_field([moved,first],1,True) is None
    assert fresh_field([first],0) is None
    moved.set("focused","true")
    assert fresh_field([first,moved],1,True) is moved
    assert keyboard_shown("mInputShown=true") and not keyboard_shown("mInputShown=false")
    # XML leaf controls are valid selections even though bool(element) is
    # false when they have no children. Exercise the actual polling helper.
    from unittest.mock import patch
    with patch.object(ui,"nodes",return_value=[doc]):
        assert wait_for(document_save,1) is doc

def main():
    self_test()
    if "--self-test" in sys.argv: return
    assert ui.adb("shell","getprop","ro.kernel.qemu").strip()=="1", "Synthetic backup test requires emulator"
    # Called after actual synthetic SIM recording was saved, settings page open.
    # Keyboard appearance changes dialog bounds. Obtain a fresh node after
    # each layout and verify the selected edit field actually holds focus
    # before typing. Never tap a saved coordinate from the previous layout.
    for index in range(2):
        field=wait_for(lambda ns: fresh_field(ns,index))
        ui.tap(field)
        wait_for(lambda ns: fresh_field(ns,index,focused=True),15)
        ui.adb("shell","input","text",FIXTURE)
    # Prefer the currently visible enabled action; if the IME obscures it,
    # only send Back when the dialog is still present and Android confirms
    # that the input method is shown.
    found=ui.nodes()
    button=choose_location(found)
    if button is None and len(password_fields(found))==2 and keyboard_shown(
        ui.adb("shell","dumpsys","input_method")
    ):
        ui.adb("shell","input","keyevent","KEYCODE_BACK")
    button=wait_for(choose_location,20)
    ui.tap(button)
    ui.tap(wait_for(document_save,40))
    wait_for(lambda ns: next((n for n in ns if n.get("package")==PKG and
                             "Encrypted backup saved" in (n.get("text") or "")),None),60)
    print("PASS: signed VREC created encrypted local backup using real Android picker")

if __name__=="__main__": main()
