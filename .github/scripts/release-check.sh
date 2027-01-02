#!/usr/bin/env bash
# Runs on a booted emulator with the minified release build (R8, like the published APK):
# starts it, records a SIM call through the real shell helper, including one that was already
# running when VREC's process was replaced, and lets the app write transcripts without internet.
set -euo pipefail
# No "grep -q" behind a pipe: it leaves early, and pipefail then reports the command before it as failed.
PKG=com.vrec.app
DATA=/data/data/$PKG
REC=/sdcard/Android/data/$PKG/files/recordings
HERE="$(cd "$(dirname "$0")" && pwd)"
WORK="${RUNNER_TEMP:-/tmp}/vrec-check"; mkdir -p "$WORK"
reliability() { python3 "$HERE/reliability_smoke.py" "$@"; }
reliability self-test
python3 "$HERE/startup_compare.py" --self-test
python3 "$HERE/ui.py" self-test
ui() { python3 "$HERE/ui.py" "$@"; }
shot() { mkdir -p "$WORK/shots"; adb exec-out screencap -p > "$WORK/shots/$1.png" || true; }

fail() {
  echo "::error title=Release check::$1"
  shot failure
  ui show || true
  adb logcat -d -b crash | tail -60 || true
  adb logcat -d | grep -E "VREC|VRecCapture|E AndroidRuntime|sherpa|com.vrec.app/.*TranscriptService" | tail -120 || true
  adb shell "tail -40 /data/local/tmp/vrec-capture.out" || true
  exit 1
}
root() { adb root >/dev/null; sleep 3; adb wait-for-device; }
alive() {
  adb shell pidof "$PKG" >/dev/null || fail "$1: the app is not running"
  if adb logcat -d -b crash | grep "$PKG" >/dev/null; then fail "$1: the app crashed"; fi
}
logged() { # logged "text" seconds
  for _ in $(seq "$2"); do
    if adb logcat -d -s VREC | grep -F "$1" >/dev/null; then return 0; fi
    sleep 1
  done
  return 1
}
open_app() { adb shell am start -W -n "$PKG/.MainActivity" >/dev/null; sleep 4; }

chmod +x gradlew
./gradlew --no-daemon assembleRelease -PemulatorAbi=true
APK=app/build/outputs/apk/release/app-release.apk
if [ ! -f "$APK" ]; then
  BT=$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)
  keytool -genkeypair -keystore "$WORK/check.jks" -storepass checkcheck -alias check -keyalg RSA -dname CN=check -validity 30
  "$BT/apksigner" sign --ks "$WORK/check.jks" --ks-pass pass:checkcheck --out "$WORK/check.apk" app/build/outputs/apk/release/app-release-unsigned.apk
  APK="$WORK/check.apk"
fi
python3 -B scripts/test_verify_updater_native_apk.py
python3 scripts/verify-rust-ogg-apk.py "$APK" --emulator
python3 scripts/verify-adb-native-apk.py "$APK" arm64-v8a armeabi-v7a x86_64
# Public stable APKs contain phone ABIs only. Build the exact trusted PR
# base source with its existing emulatorAbi switch instead, and measure the
# same minified variant on the same emulator. This is not an installation of
# the published phone APK. No permissions granted and no helper started yet.
rm -f "$WORK/baseline.apk"
if [ -n "${VREC_BASELINE_REF:-}" ]; then
  [[ "$VREC_BASELINE_REF" =~ ^[0-9a-f]{40}$ ]] || fail "Invalid baseline commit"
  git fetch --no-tags origin "$VREC_BASELINE_REF"
  git worktree add --detach "$WORK/baseline-source" "$VREC_BASELINE_REF"
  (
    cd "$WORK/baseline-source"
    chmod +x gradlew
    ./gradlew --no-daemon assembleRelease -PemulatorAbi=true
    test -s app/build/outputs/apk/release/app-release.apk
    cp app/build/outputs/apk/release/app-release.apk "$WORK/baseline.apk"
  )
  git worktree remove --force "$WORK/baseline-source"
  echo "Built exact stable source $VREC_BASELINE_REF for the emulator (not public ARM APK)."
fi
root
adb logcat -G 16M
cold_runs() {
  local prefix="$1"
  for index in 1 2 3; do
    adb shell am force-stop "$PKG"
    adb logcat -c; adb logcat -b crash -c
    reliability start "$PKG" "$WORK/shots" "$prefix-$index"
    alive "$prefix launch $index"
  done
}
if [ -s "$WORK/baseline.apk" ]; then
  adb install -r "$WORK/baseline.apk"
  cold_runs baseline-cold
  adb uninstall "$PKG"
fi
adb install -r "$APK"
adb logcat -c; adb logcat -b crash -c

# --- Start ---------------------------------------------------------------
cold_runs candidate-cold
# Keep the established cold-start artifact name for tooling consuming it.
cp "$WORK/shots/candidate-cold-3.json" "$WORK/shots/cold-start.json"
if [ -s "$WORK/baseline.apk" ]; then
  python3 "$HERE/startup_compare.py" "$WORK/shots"
fi
alive "First start without permissions"
for p in READ_PHONE_STATE READ_CALL_LOG READ_CONTACTS RECORD_AUDIO POST_NOTIFICATIONS; do
  adb shell pm grant "$PKG" "android.permission.$p"
done
adb shell am force-stop "$PKG"

# --- The real recording helper, started as Android's shell user -------------
TOKEN=$(head -c 32 /dev/urandom | xxd -p | tr -d '\n')
OWNER=$(adb shell stat -c %u "$DATA" | tr -d '\r')
put_prefs() { # name, xml lines
  printf "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map>\n%s\n</map>\n" "$2" > "$WORK/$1.xml"
  adb push "$WORK/$1.xml" "$DATA/shared_prefs/$1.xml" >/dev/null
  adb shell "chown $OWNER:$OWNER $DATA/shared_prefs/$1.xml; chmod 660 $DATA/shared_prefs/$1.xml; restorecon $DATA/shared_prefs/$1.xml"
}
put_prefs vrec_experimental_recorder "<string name=\"shell_daemon_token\">$TOKEN</string>"
put_prefs vrec '<boolean name="recording_enabled" value="true" /><boolean name="auto_record" value="false" />'
put_prefs vrec_connection '<string name="connection_backend">ADB</string>'
# Disposable emulator only: reset synthetic cached update offers/check
# cooldown after cold-start benchmark. Default stable channel is unchanged;
# the normal onResume route now actually reads and validates the feed.
put_prefs app_updater ''
adb push app/src/main/assets/vrec-capture.jar /data/local/tmp/vrec-capture.jar >/dev/null
adb shell "chown shell:shell /data/local/tmp/vrec-capture.jar; chmod 600 /data/local/tmp/vrec-capture.jar"
# As user 2000 without restarting adbd: that would end everything it started, the helper included.
cat > "$WORK/start-helper.sh" <<EOF
[ "\$(id -u)" = 2000 ] || exit 1
export VREC_TOKEN=$TOKEN VREC_MODE=2 VREC_WAIT_OUTGOING=0 VREC_TRACK=0 VREC_VOIP= VREC_ANSWER=
export CLASSPATH=/data/local/tmp/vrec-capture.jar
setsid nohup app_process / com.vrec.app.shell.Main 28473 </dev/null >/data/local/tmp/vrec-capture.out 2>&1 &
EOF
adb push "$WORK/start-helper.sh" /data/local/tmp/start-helper.sh >/dev/null
adb shell "chown shell:shell /data/local/tmp/start-helper.sh; su 2000 sh /data/local/tmp/start-helper.sh"
sleep 4
helper_pid() { adb shell "ps -A -o USER,PID,ARGS" | awk '$1 == "shell" && /com[.]vrec[.]app[.]shell[.]Main/ {print $2}'; }
helper_runs() { [ -n "$(helper_pid)" ]; }
helper_runs || fail "The helper did not start as Android's shell user"
open_app; alive "Start next to the helper"
reliability screen "$PKG" "$WORK/shots" dashboard-home "Call recording" "Recordings"
reliability appearance "$PKG" "$WORK/shots" dashboard-home-dark-large "Call recording"


# Open the real shared updater UI in the minified release without changing
# update channels, authorizing a transfer, or installing any update.
ui tap "Settings" 20 || fail "No Settings for shared updater smoke"
reliability screen "$PKG" "$WORK/shots" dashboard-settings-grouped "Capture and playback" "Recording" "About & updates"
reliability appearance "$PKG" "$WORK/shots" dashboard-settings-grouped-large "Capture and playback" "Recording"
ui tap "Connection" 20 || fail "No Connection destination in grouped Settings"
ui wait "Connection selection" 20 || fail "Connection did not open"
reliability screen "$PKG" "$WORK/shots" connection-settings "Connection selection"
reliability appearance "$PKG" "$WORK/shots" connection-settings-dark-large "Connection selection"
ui tap "Navigate up" 20 || fail "No return to grouped Settings from Connection"
ui tap "About & updates" 20 || fail "No shared updater page"
ui wait "Experimental updates" 20 || fail "Shared updater page did not render"
alive "Shared updater page open"
# Real consumer metadata validation, never grant permissions, change channel
# or download/install an update. Native execution is required, not just JNI presence.
UPDATER_NATIVE=no
for _ in $(seq 45); do
  if adb logcat -d -s N2K02Updater | grep -E "Rust metadata (array|object) scan active" >/dev/null; then
    UPDATER_NATIVE=yes
    break
  fi
  sleep 1
done
[ "$UPDATER_NATIVE" = yes ] || fail "The minified shared updater did not execute the Rust metadata scanner"
echo "::notice title=Rust updater metadata::Native scan active in real VREC consumer"
shot updater-page
reliability appearance "$PKG" "$WORK/shots" updater-page-dark-large "Experimental updates"
ui tap "Home" 20 || fail "No Home after shared updater check"
echo "::notice title=Shared updater::Minified app updater page rendered"

# --- A call that was already running when VREC's process was replaced ----------
adb emu gsm call 59991111; sleep 4
adb emu gsm accept 59991111 || true; sleep 1
adb shell input keyevent KEYCODE_CALL; sleep 4
adb shell dumpsys telephony.registry | grep "mCallState=2" >/dev/null || fail "The emulated call was not answered"
adb shell "kill -9 \$(pidof $PKG)"; sleep 2
open_app; alive "Reopened in the middle of a call"
logged "Recovered a SIM call that was already in progress" 20 || fail "The running call was not found again"
helper_runs || fail "The helper is gone"
open_app # keep the recovered call running, but bring VREC above the system call UI
ui wait "Record manually" 40 || fail "Record is not offered during the running call"
reliability screen "$PKG" "$WORK/shots" call-found-again "Record manually" || fail "Could not capture VREC while the recovered call is active"
ui tap "Record" 10 || fail "Record could not be tapped"
logged "Authenticated shell confirmed manual recording segment" 25 || fail "The helper did not confirm a recording"
sleep 12; alive "Recording"
# Quit during an authenticated active recording must not tear down or restart the helper.
ACTIVE_HELPER=$(helper_pid)
ACTIVE_APP=$(adb shell pidof "$PKG" | tr -d '\r')
[ -n "$ACTIVE_HELPER" ] && [ -n "$ACTIVE_APP" ] || fail "Active recording process missing"
ui tap "Quit" 10 || fail "Quit not offered during recording"
sleep 2; alive "Quit refused during recording"
[ "$(helper_pid)" = "$ACTIVE_HELPER" ] || fail "Active recording helper stopped or restarted by Quit"
[ "$(adb shell pidof "$PKG" | tr -d '\r')" = "$ACTIVE_APP" ] || fail "App restarted after active Quit"
ui wait "Quit" 10 || fail "Active Quit closed the app"
adb shell dumpsys telephony.registry | grep "mCallState=2" >/dev/null || fail "Active Quit ended the call"
echo "::notice title=Active recording Quit::The active call and original recorder stayed running"
adb emu gsm cancel 59991111
for _ in $(seq 40); do
  SAVED=$(adb shell "ls $REC/*.ogg $REC/*.m4a 2>/dev/null" | tr -d '\r' | sed -n 1p || true)
  [ -n "$SAVED" ] && break
  sleep 1
done
[ -n "${SAVED:-}" ] || fail "The recording was not saved"
logged "Ogg integrity verified: Rust" 10 || fail "The minified app did not verify the complete recovered recording through Rust"
adb logcat -d -s VREC | grep -F "Ogg integrity verified: Rust" | tail -1
SIZE=$(adb shell stat -c %s "$SAVED" | tr -d '\r')
[ "$SIZE" -gt 0 ] || fail "The saved call recording is empty"
echo "::notice title=Manual start::A call found again after a restart was recorded: $(basename "$SAVED"), $SIZE bytes"
adb shell "cat '$SAVED.json'" | grep '"direction":"INCOMING"' >/dev/null || fail "The recovered call has the wrong direction"
alive "After the call"
open_app
ui wait "Call recording" 20 || fail "Home did not return after the synthetic call"
logged "Recording inventory summary: Rust" 15 || fail "The real Home inventory did not execute the native summary"

# Real minified app path: the recovered synthetic call includes metadata. The
# Android document picker creates a local encrypted backup; assert backend
# proof rather than only checking that the native ELF is present.
ui tap "Settings" 20 || fail "No Settings for backup"
ui tap "Backup & restore" 20 || fail "No encrypted backup page"
reliability screen "$PKG" "$WORK/shots" backup-settings "Create encrypted backup" "Restore from backup"
reliability appearance "$PKG" "$WORK/shots" backup-settings-dark-large "Create encrypted backup"
ui tap "Create encrypted backup" 20 || fail "No backup create action"
python3 "$HERE/backup_export_check.py" || fail "Signed encrypted backup failed"
logged "Backup metadata preflight: Rust" 10 || fail "Signed backup did not run Rust metadata preflight"
ui tap "Home" 20 || fail "No Home after local backup"

# --- Transcripts ------------------------------------------------------------
ui tap "Settings" 15 || fail "No Settings"
ui tap "Transcripts" 15 || fail "No Transcripts page"
ui tap "Write down calls" 15 || fail "Transcripts could not be switched on"
for _ in $(seq 180); do
  if adb logcat -d -s VREC | grep -F "Speech model ready" >/dev/null; then break; fi
  sleep 2
done
logged "Speech model ready" 1 || fail "The speech model was not downloaded"
ui wait "Works without internet" 20 || fail "Settings does not say the model is ready"
reliability screen "$PKG" "$WORK/shots" settings "Write down calls"
reliability appearance "$PKG" "$WORK/shots" transcripts-dark-large "Transcripts"
adb shell "du -sh $DATA/files/speech-model"

# From here on the phone has no connection at all.
adb shell cmd connectivity airplane-mode enable; sleep 3
if adb shell "ping -c 1 -W 3 8.8.8.8" >/dev/null 2>&1; then fail "The emulator is still online"; fi

BASE=https://huggingface.co/csukuangfj/sherpa-onnx-whisper-base/resolve/main/test_wavs
curl -fsSL --retry 5 -o "$WORK/0.wav" "$BASE/0.wav"; curl -fsSL --retry 5 -o "$WORK/1.wav" "$BASE/1.wav"
SAID0="after early nightfall the yellow lamps would light up here and there the squalid quarter of the brothels"
SAID1="god as a direct consequence of the sin which man thus punished had given her a lovely child whose place was on that same dishonored bosom to connect her parent forever with the race and descent of mortals and to be finally a blessed soul in heaven"
# A short call, and a six-minute one with pauses.
ffmpeg -v error -y -i "$WORK/1.wav" -ar 48000 -ac 1 -c:a libopus -b:a 32k "$WORK/20260101_090000_IN.ogg"
ffmpeg -v error -y -i "$WORK/0.wav" -i "$WORK/1.wav" -filter_complex "[0]apad=pad_dur=1.5[a];[1]apad=pad_dur=4[b];[a][b]concat=n=2:v=0:a=1,aloop=loop=11:size=480000[o]" \
  -map "[o]" -ar 48000 -ac 1 -c:a libopus -b:a 32k "$WORK/20260101_100000_OUT.ogg"
transcript() { adb exec-out cat "$DATA/files/transcripts/$1.json" 2>/dev/null; }
finished() { transcript "$1" | grep '"complete":true' >/dev/null; }
for f in 20260101_090000_IN 20260101_100000_OUT; do
  adb push "$WORK/$f.ogg" "$REC/$f.ogg" >/dev/null
  adb shell "chown $OWNER:ext_data_rw $REC/$f.ogg; chmod 660 $REC/$f.ogg"
done

ask() { # open a recording's details and ask for its transcript
  adb shell am force-stop "$PKG"; open_app
  ui tap "Recordings" 15 || fail "No Recordings"
  logged "Recording library numeric index: Rust" 15 || fail "Signed recording library did not execute native numeric index"
  if [ "$1" = "09:00" ]; then
    # The first matching visible Incoming label is the filter chip above rows.
    ui tap-first "Incoming" 15 || fail "No incoming filter chip"
    logged "Recording library filter index: Rust" 15 || fail "Signed recording library did not execute native filter"
    ui wait "09:00" 15 || fail "Incoming synthetic recording disappeared"
    ui tap-first "All recordings" 15 || fail "No all-recordings filter chip"
  fi
  ui tap "$1" 15 || fail "Recording $1 is not in the list"
  ui wait "Transcript" 15 || fail "No transcript section"
}
adb shell dumpsys battery set ac 0; adb shell dumpsys battery set usb 0   # Older recordings wait for a charger.
ask "09:00"
ui tap "Write" 15 || fail "No button to write the transcript"
for _ in $(seq 120); do finished 20260101_090000_IN.ogg && break; sleep 1; done
finished 20260101_090000_IN.ogg || fail "The short transcript never finished"
transcript 20260101_090000_IN.ogg > "$WORK/short.json"
python3 "$HERE/transcript_check.py" "short call" "$WORK/short.json" 0.25 1 "$SAID1" || fail "The short transcript is wrong"
ui wait "Key points" 15 || fail "The details do not show the transcript"
logged "Speech PCM conversion: Rust" 15 || fail "The real decoded transcript did not run the Rust PCM converter"
logged "Waveform PCM peak: Rust" 30 || fail "The real saved-recording waveform did not run the Rust PCM peak reducer"
logged "Call insights ranking backend: Rust" 15 || fail "Minified app did not run the native extractive ranking"
reliability screen "$PKG" "$WORK/shots" details "Key points"
alive "After a transcript"

# Older recordings, in the background and while charging, with the speech process killed halfway.
adb shell dumpsys battery reset; adb shell dumpsys battery set ac 1; adb shell dumpsys battery set level 90
adb shell am force-stop "$PKG"; open_app; ui tap "Recordings" 15 || fail "No Recordings"
adb shell cmd jobscheduler run -f "$PKG" 2000000103 || true
PEAK=0; KILLED=no
for _ in $(seq 900); do
  finished 20260101_100000_OUT.ogg && break
  PID=$(adb shell pidof "$PKG:transcribe" | tr -d '\r' || true)
  if [ -n "$PID" ]; then
    PSS=$(adb shell dumpsys meminfo "$PID" | awk '/TOTAL PSS:/ && !seen {print $3; seen=1}' || true); PSS=${PSS:-0}
    [ "$PSS" -gt "$PEAK" ] && PEAK=$PSS
    WRITTEN=$(transcript 20260101_100000_OUT.ogg | grep -o '\],\[' | wc -l || true)
    if [ "$KILLED" = no ] && [ "$WRITTEN" -ge 3 ]; then
      adb shell "kill -9 $PID"; KILLED=yes; sleep 2
      adb shell cmd jobscheduler run -f "$PKG" 2000000103 || true
    fi
  fi
  sleep 1
done
finished 20260101_100000_OUT.ogg || fail "The long transcript never finished"
[ "$KILLED" = yes ] || fail "The speech process was never interrupted"
transcript 20260101_100000_OUT.ogg > "$WORK/long.json"
python3 "$HERE/transcript_check.py" "long call, interrupted once" "$WORK/long.json" 0.25 12 "$SAID0 $SAID1" || fail "The long transcript is wrong"
adb shell am force-stop "$PKG"; open_app; ui tap "Recordings" 15 || fail "No Recordings"; sleep 2; reliability screen "$PKG" "$WORK/shots" recordings "More recording options"
reliability appearance "$PKG" "$WORK/shots" recordings-dark-large "More recording options"

# --- Deleting a recording, or choosing another language, while its transcript is being written -------
PROBLEMS=0
problem() { echo "::error title=Transcript safety::$1"; PROBLEMS=$((PROBLEMS + 1)); shot "problem-$PROBLEMS"; }
lines() { transcript "$1" | grep -o '\],\[' | wc -l | tr -d ' ' || true; }
only_recording() { # name, how often the two clips are repeated: a long call, alone in the library
  adb shell am force-stop "$PKG"; adb shell "rm -rf $REC/* $REC/.trash"
  ffmpeg -v error -y -i "$WORK/0.wav" -i "$WORK/1.wav" -filter_complex "[0]apad=pad_dur=1.5[a];[1]apad=pad_dur=4[b];[a][b]concat=n=2:v=0:a=1,aloop=loop=$(($2 - 1)):size=480000[o]" \
    -map "[o]" -ar 48000 -ac 1 -c:a libopus -b:a 32k "$WORK/$1"
  adb push "$WORK/$1" "$REC/$1" >/dev/null
  adb shell "chown $OWNER:ext_data_rw $REC/$1; chmod 660 $REC/$1"
}
write_until_busy() { # name, time in the list: ask for the transcript and wait until some of it is there
  ask "$2"; ui tap "Write" 15 || fail "No button to write $1"
  for _ in $(seq 90); do [ "$(lines "$1")" -ge 3 ] && return 0; sleep 1; done
  fail "The transcript of $1 never started"
}
step() { # what to tap, and what that must bring up; a tap can get lost while a screen is still moving
  for _ in 1 2 3; do ui tap "$1" 10 && ui wait "$2" 6 && return 0; sleep 1; done
  return 1
}
left_of() { adb shell "ls -A $DATA/files/transcripts $DATA/files/transcripts/queue $REC $REC/.trash 2>/dev/null" | tr -d '\r' | grep -F "$1" || true; }

GONE=20260101_110000_IN.ogg
only_recording "$GONE" 50
write_until_busy "$GONE" "11:00"
STALE=$(left_of 20260101_100000)
[ -z "$STALE" ] || problem "Transcripts of recordings that no longer exist are still there: $STALE"
ui dismiss-sheet "More recording options" 45 || fail "Recording details did not close before trash test"
to_trash() { # from the list to Recently Deleted, with the only recording in it
  sleep 2; step "More recording options" "Delete all recordings" || fail "No library menu"
  step "Delete all recordings" "Move to trash" || fail "No delete action"
  step "Move to trash" "0 saved" || fail "The recording was not moved to the trash"
  step "More recording options" "Recently Deleted" || fail "No library menu"
  step "Recently Deleted" "Delete forever" || fail "The recording is not in Recently Deleted"
}
to_trash
BEFORE=$(lines "$GONE"); sleep 12; AFTER=$(lines "$GONE")
[ "$BEFORE" = "$AFTER" ] || problem "The transcript went on in the trash: $BEFORE, then $AFTER lines"
ui tap "Restore" 10 || fail "No Restore"
for _ in $(seq 60); do NOW=$(lines "$GONE"); [ "$NOW" -gt "$AFTER" ] && break; sleep 1; done
if [ "$NOW" -gt "$AFTER" ]; then echo "::notice title=Restored::The transcript went on by itself, from $AFTER to $NOW lines"
else problem "The transcript did not go on after restoring"; fi
step "Back" "Recording actions" || fail "No way back from Recently Deleted"
to_trash
step "Delete forever" "Delete permanently?" || fail "No confirmation for deleting forever"
if finished "$GONE"; then fail "The transcript was finished before the recording was deleted, so this proves nothing"; fi
BUSY=$(adb shell pidof "$PKG:transcribe" | tr -d '\r' || true)
ui tap "Delete forever" 10 || fail "No confirmation for deleting forever"
sleep 3; BACK=""
for _ in $(seq 45); do BACK=$(left_of "$GONE"); [ -n "$BACK" ] && break; sleep 1; done
if [ -n "$BACK" ]; then problem "Deleted for good while being written (speech process ${BUSY:-gone}), and this came back: $(echo $BACK)"
else echo "::notice title=Deleted while being written::Nothing of the recording is left after 45 s"; fi
alive "After deleting"

MIXED=20260101_120000_IN.ogg
only_recording "$MIXED" 30
write_until_busy "$MIXED" "12:00"
ui dismiss-sheet "More recording options" 45 || fail "Recording details did not close before language test"
sleep 2; ui tap "Settings" 15 || fail "No Settings"
sleep 3
step "Transcripts" "Write down calls" || fail "No Transcripts page"
step "Language spoken" "French" || fail "No language choice"
ui tap "French" 10 || fail "French is not offered"
if finished "$MIXED"; then fail "The transcript was finished before the language changed, so this proves nothing"; fi
sleep 3
PID=$(adb shell pidof "$PKG:transcribe" | tr -d '\r' || true); [ -z "$PID" ] || adb shell "kill -9 $PID"
sleep 2; adb shell cmd jobscheduler run -f "$PKG" 2000000101 || true
for _ in $(seq 900); do finished "$MIXED" && break; sleep 1; done
finished "$MIXED" || fail "The transcript never finished after the language changed"
transcript "$MIXED" > "$WORK/language.json"
python3 "$HERE/transcript_check.py" --one-language fr "$WORK/language.json" || problem "The language changed halfway and the transcript is not in one language"
[ "$PROBLEMS" = 0 ] || fail "$PROBLEMS transcript safety checks failed"

# --- Numeric inventory retention: disposable synthetic files only ----------
# Exercise the existing opt-in policy through the real Recordings entry point.
# A stale non-favorite moves with its sidecar; a stale favorite and a recent
# recording remain. No new retention setting or delete authority is added.
[ "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" = 1 ] || fail "Retention fixture requires emulator"
adb shell am force-stop "$PKG"
NOW_S=$(adb shell date +%s | tr -d '\r')
[[ "$NOW_S" =~ ^[0-9]+$ ]] || fail "Could not read emulator clock"
OLD_MS=$(((NOW_S - 45 * 86400) * 1000))
RECENT_MS=$(((NOW_S - 2 * 86400) * 1000))
ffmpeg -v error -y -f lavfi -i sine=frequency=440:duration=0.15 -ar 48000 -ac 1 -c:a libopus "$WORK/retention-fixture.ogg"
retention_fixture() {
  local file="$1" started="$2" favorite="$3"
  printf '{"startedAt":%s,"favorite":%s,"durationMs":150,"direction":"UNKNOWN"}' "$started" "$favorite" > "$WORK/retention.json"
  adb push "$WORK/retention-fixture.ogg" "$REC/$file" >/dev/null
  adb push "$WORK/retention.json" "$REC/$file.json" >/dev/null
  adb shell "chown $OWNER:ext_data_rw $REC/$file $REC/$file.json; chmod 660 $REC/$file $REC/$file.json"
}
retention_fixture inventory-old.ogg "$OLD_MS" false
retention_fixture inventory-favorite.ogg "$OLD_MS" true
retention_fixture inventory-recent.ogg "$RECENT_MS" false
open_app
ui tap "Recordings" 20 || fail "No Recordings for default retention"
ui wait "4 saved" 30 || fail "Synthetic retention library did not load"
adb shell "test -f $REC/inventory-old.ogg" || fail "Default Never moved a synthetic recording"

# Existing preference, set only on the disposable emulator. Reuse the normal
# Recordings/cleanup path; do not call a special test-only native entry point.
adb shell am force-stop "$PKG"
put_prefs vrec '<boolean name="recording_enabled" value="true" /><boolean name="auto_record" value="false" /><int name="saved_retention_days" value="30" />'
open_app
ui tap "Recordings" 20 || fail "No Recordings for opted-in retention"
logged "Recording retention candidates: Rust" 20 || fail "Real retention did not execute Rust advisory candidates"
for _ in $(seq 30); do
  adb shell "test -f $REC/.trash/inventory-old.ogg && test -f $REC/.trash/inventory-old.ogg.json" && break
  sleep 1
done
adb shell "test -f $REC/.trash/inventory-old.ogg && test -f $REC/.trash/inventory-old.ogg.json && test ! -e $REC/inventory-old.ogg" || fail "Old non-favorite did not move with metadata"
adb shell "test -f $REC/inventory-favorite.ogg && test -f $REC/inventory-favorite.ogg.json && test -f $REC/inventory-recent.ogg && test -f $REC/inventory-recent.ogg.json" || fail "Favorite or recent recording was not preserved"
echo "::notice title=Rust inventory retention::Default Never protected old files; opted-in retention moved stale non-favorite and preserved favorite/recent"
adb shell am force-stop "$PKG"
put_prefs vrec '<boolean name="recording_enabled" value="true" /><boolean name="auto_record" value="false" />'
open_app

MAIN=$(adb shell dumpsys meminfo "$PKG" | awk '/TOTAL PSS:/ && !seen {print $3; seen=1}' || true)
echo "::notice title=Memory::speech process at most $((PEAK / 1024)) MB, recorder process $((MAIN / 1024)) MB"
helper_runs || fail "The recording helper did not survive"
alive "At the end"
ui tap "Quit" 15 || fail "Quit control not found"
for _ in $(seq 40); do helper_runs || break; sleep 1; done
if helper_runs; then fail "Quit left the shell recording helper running"; fi
reliability quiet "$PKG" "$WORK/shots" quit-idle
if helper_runs; then fail "Shell helper restarted after Quit"; fi
echo "The release build recorded a recovered call and wrote its transcripts offline."
