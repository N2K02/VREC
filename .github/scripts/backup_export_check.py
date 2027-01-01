#!/usr/bin/env python3
"""Signed emulator's ordinary local backup entry point; synthetic fixture only."""
import re
import sys
import time
import ui

PKG = "com.vrec.app"
DOCS = {"com.android.documentsui", "com.google.android.documentsui"}
FIXTURE = "VrecTest2027"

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
    # A disabled Compose button can still have an enabled text descendant.
    # Require the actual clickable button/ancestor, not its text leaf.
    return next((n for n in found if n.get("package")==PKG and
                 n.get("clickable")=="true" and n.get("enabled")=="true" and
                 any("Choose location" in (c.get("text"),c.get("content-desc"))
                     for c in n.iter("node"))),None)

def password_count(node):
    value=node.get("text") or ""
    if value in ("","Passphrase","Confirm passphrase"):
        return 0
    # The emulator exposes masked characters; some keyboards briefly show the
    # last typed character. Never print an editable field value.
    if len(value)<=len(FIXTURE) and all(c in "•*" or c==FIXTURE[i] for i,c in enumerate(value)):
        return len(value)
    return -1

def focused_at_length(found,index,length):
    field=fresh_field(found,index,focused=True)
    return field if field is not None and password_count(field)==length else None

def type_field(index):
    for attempt in range(3):
        field=wait_for(lambda ns:fresh_field(ns,index))
        ui.tap(field)
        focused=wait_for(lambda ns:fresh_field(ns,index,focused=True),15)
        if password_count(focused)!=0:
            ui.adb("shell","input","keyevent","KEYCODE_MOVE_END")
            ui.adb("shell","input","keyevent",*(["KEYCODE_DEL"]*(len(FIXTURE)+4)))
            wait_for(lambda ns:focused_at_length(ns,index,0),10)
        try:
            # input text can drop key events on a loaded emulator. Verify the
            # exact masked character count for each short chunk before sending
            # the next; re-enter from a cleared, freshly focused field if short.
            for start in range(0,len(FIXTURE),3):
                chunk=FIXTURE[start:start+3]
                ui.adb("shell","input","text",chunk)
                wait_for(lambda ns:focused_at_length(ns,index,start+len(chunk)),8)
            return
        except AssertionError:
            if attempt==2: raise AssertionError("Synthetic password field did not receive all characters")
    raise AssertionError("Synthetic password entry failed")

def keyboard_shown(dump):
    return re.search(r"\bmInputShown=true\b",dump) is not None

def document_save(found):
    # Ignore text descendants of a disabled picker button and any overlay.
    # The Android launcher occasionally ANRs on a loaded CI emulator; the
    # generic ui.nodes() clears its Wait dialog before returning a fresh tree.
    if any("isn't responding" in (n.get("text") or "") for n in found):
        return None
    return next((n for n in found if n.get("package") in DOCS
                 and n.get("clickable") == "true" and n.get("enabled") == "true"
                 and any((c.get("text") or c.get("content-desc") or "").lower() == "save"
                         for c in n.iter("node"))), None)

def picker_returned(found):
    return any(n.get("package")==PKG for n in found) and not any(
        n.get("package") in DOCS for n in found) and not any(
        "isn't responding" in (n.get("text") or "") for n in found)

def picker_outcome(found):
    if picker_returned(found):
        return ("app", None)
    button=document_save(found)
    return ("picker", button) if button is not None else None

def save_document():
    # If an external ANR swallowed the Save tap, do not wait for an export
    # which never started. Retry only after the same real, enabled document
    # picker Save control is visible in a fresh tree, never if VREC returned.
    for attempt in range(3):
        state, button=wait_for(picker_outcome,40)
        if state=="app":
            return
        ui.tap(button)
        try:
            wait_for(lambda ns: True if picker_returned(ns) else None,20)
            return
        except AssertionError:
            if attempt==2:
                raise AssertionError("Android document picker did not return to VREC")
    raise AssertionError("Android document picker did not return to VREC")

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
    doc=ET.fromstring('<node package="com.google.android.documentsui" text="SAVE" enabled="true" clickable="true"/>')
    wrong=ET.fromstring('<node package="com.example.fake" text="Save"/>')
    assert password_fields([fake,field])==[field]
    assert document_save([wrong,doc]) is doc
    assert document_save([wrong]) is None
    blocked=ET.fromstring('<node package="android" text="Pixel Launcher isn&apos;t responding"/>')
    disabled_doc=ET.fromstring('<node package="com.google.android.documentsui" enabled="false" clickable="true"><node text="SAVE" enabled="true"/></node>')
    assert document_save([disabled_doc]) is None
    assert document_save([doc,blocked]) is None
    assert picker_outcome([doc]) == ("picker",doc)
    assert picker_outcome([doc,blocked]) is None
    assert picker_outcome([field]) == ("app",None)
    assert not picker_returned([doc,field])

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
    leaf=ET.fromstring('<node package="com.vrec.app" text="Choose location" enabled="true"/>')
    disabled=ET.fromstring('<node package="com.vrec.app" clickable="true" enabled="false"><node text="Choose location" /></node>')
    enabled=ET.fromstring('<node package="com.vrec.app" clickable="true" enabled="true"><node text="Choose location" /></node>')
    assert choose_location([leaf,disabled]) is None
    assert choose_location([leaf,enabled]) is enabled
    moved.set("text","•••")
    assert password_count(moved)==3
    assert focused_at_length([first,moved],1,3) is moved
    assert focused_at_length([first,moved],1,12) is None
    moved.set("text","••X")
    assert password_count(moved)==-1
    # XML leaf controls are valid selections even though bool(element) is
    # false when they have no children. Exercise the actual polling helper.
    from unittest.mock import patch
    with patch.object(ui,"nodes",return_value=[doc]):
        assert wait_for(document_save,1) is doc
    def fake_wait(find,timeout=45):
        # First Save is swallowed by the unrelated launcher ANR; second fresh
        # enabled picker Save succeeds. Never re-send after app return.
        if find is picker_outcome:
            return ("picker",doc)
        if fake_wait.calls == 0:
            fake_wait.calls += 1
            raise AssertionError("fixture mimics swallowed Save")
        return True
    fake_wait.calls=0
    with patch(__name__+".wait_for",side_effect=fake_wait), patch.object(ui,"tap") as tapped:
        save_document()
        assert tapped.call_count == 2
    with patch(__name__+".wait_for",return_value=("app",None)), patch.object(ui,"tap") as tapped:
        save_document()
        assert tapped.call_count == 0

def main():
    self_test()
    if "--self-test" in sys.argv: return
    assert ui.adb("shell","getprop","ro.kernel.qemu").strip()=="1", "Synthetic backup test requires emulator"
    # Called after actual synthetic SIM recording was saved, settings page open.
    # Keyboard appearance changes dialog bounds. Obtain a fresh node after
    # each layout and verify the selected edit field actually holds focus
    # before typing. Never tap a saved coordinate from the previous layout.
    for index in range(2):
        type_field(index)
    found=ui.nodes()
    button=choose_location(found)
    if button is None and len(password_fields(found))==2 and keyboard_shown(
        ui.adb("shell","dumpsys","input_method")
    ):
        ui.adb("shell","input","keyevent","KEYCODE_BACK")
    # The actual enabled button additionally proves passphrase confirmation
    # matches, not only that masked text has the expected length.
    try:
        button=wait_for(choose_location,15)
    except AssertionError:
        # A rare same-length wrong character can still leave confirmation
        # disabled. One bounded retry enters both fields anew.
        for index in range(2): type_field(index)
        found=ui.nodes()
        if choose_location(found) is None and len(password_fields(found))==2 and keyboard_shown(
            ui.adb("shell","dumpsys","input_method")
        ):
            ui.adb("shell","input","keyevent","KEYCODE_BACK")
        button=wait_for(choose_location,15)
    ui.tap(button)
    wait_for(document_save,40)
    save_document()
    wait_for(lambda ns: next((n for n in ns if n.get("package")==PKG and
                             "Encrypted backup saved" in (n.get("text") or "")),None),60)
    print("PASS: signed VREC created encrypted local backup using real Android picker")

if __name__=="__main__": main()
