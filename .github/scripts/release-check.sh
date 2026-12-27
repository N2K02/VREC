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
root
adb logcat -G 16M
adb install -r "$APK"
adb logcat -c; adb logcat -b crash -c

# --- Start ---------------------------------------------------------------
open_app; alive "First start without permissions"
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
helper_runs() { adb shell "ps -A -o USER,ARGS" | grep "com.vrec.app.shell.Main" | grep "^shell" >/dev/null; }
helper_runs || fail "The helper did not start as Android's shell user"
open_app; alive "Start next to the helper"

# --- A call that was already running when VREC's process was replaced ----------
adb emu gsm call 59991111; sleep 4
adb emu gsm accept 59991111 || true; sleep 1
adb shell input keyevent KEYCODE_CALL; sleep 4
adb shell dumpsys telephony.registry | grep "mCallState=2" >/dev/null || fail "The emulated call was not answered"
adb shell "kill -9 \$(pidof $PKG)"; sleep 2
open_app; alive "Reopened in the middle of a call"
logged "Recovered a SIM call that was already in progress" 20 || fail "The running call was not found again"
helper_runs || fail "The helper is gone"
ui wait "Record manually" 40 || fail "Record is not offered during the running call"
shot call-found-again
ui tap "Record" 10 || fail "Record could not be tapped"
logged "Authenticated shell confirmed manual recording segment" 25 || fail "The helper did not confirm a recording"
sleep 12; alive "Recording"
adb emu gsm cancel 59991111
for _ in $(seq 40); do
  SAVED=$(adb shell "ls $REC/*.ogg $REC/*.m4a 2>/dev/null" | tr -d '\r' | sed -n 1p || true)
  [ -n "$SAVED" ] && break
  sleep 1
done
[ -n "${SAVED:-}" ] || fail "The recording was not saved"
SIZE=$(adb shell stat -c %s "$SAVED" | tr -d '\r')
echo "::notice title=Manual start::A call found again after a restart was recorded: $(basename "$SAVED"), $SIZE bytes"
adb shell "cat '$SAVED.json'" | grep '"direction":"INCOMING"' >/dev/null || fail "The recovered call has the wrong direction"
alive "After the call"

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
shot settings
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
shot details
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

# Kreol: the imported files, the runtime library and the decoder in the minified app. The real model is
# private, so a tiny one stands in for it that always writes the same words.
adb shell am force-stop "$PKG"
KREOL=$DATA/files/speech-model/kreol-ctc-int8
adb shell "mkdir -p $KREOL; cp $DATA/files/speech-model/whisper-*/silero_vad.onnx $KREOL/"
for f in model.int8.onnx tokens.txt; do adb push "$HERE/kreol-check/$f" "$KREOL/$f" >/dev/null; done
adb shell "chown -R $OWNER:$OWNER $KREOL; restorecon -R $KREOL"
adb shell "sed -i -e '/transcripts_language/d' -e 's#</map>#<string name=\"transcripts_language\">mfe</string></map>#' $DATA/shared_prefs/vrec.xml; chown $OWNER:$OWNER $DATA/shared_prefs/vrec.xml; restorecon $DATA/shared_prefs/vrec.xml"
adb push "$WORK/20260101_090000_IN.ogg" "$REC/20260101_110000_IN.ogg" >/dev/null
adb shell "chown $OWNER:ext_data_rw $REC/20260101_110000_IN.ogg; chmod 660 $REC/20260101_110000_IN.ogg"
ask "11:00"
ui tap "Write" 15 || true   # It can already be on its way.
for _ in $(seq 60); do finished 20260101_110000_IN.ogg && break; sleep 1; done
finished 20260101_110000_IN.ogg || fail "The Kreol transcript never finished"
transcript 20260101_110000_IN.ogg | grep '"model":"kreol-ctc-int8"' | grep "Mo pe ale" >/dev/null || fail "The Kreol transcript is wrong"
ui wait "Correct mistakes" 20 || fail "The Kreol transcript can't be corrected"
shot kreol-details
adb shell am force-stop "$PKG"; open_app
ui tap "Settings" 15 || fail "No Settings"
ui tap "Transcripts" 15 || fail "No Transcripts page"
ui wait "Kreol model" 20 || fail "Settings does not show the Kreol model"
shot kreol-settings
alive "After Kreol"

adb shell am force-stop "$PKG"; open_app; ui tap "Recordings" 15 || fail "No Recordings"; sleep 2; shot recordings
MAIN=$(adb shell dumpsys meminfo "$PKG" | awk '/TOTAL PSS:/ && !seen {print $3; seen=1}' || true)
echo "::notice title=Memory::speech process at most $((PEAK / 1024)) MB, recorder process $((MAIN / 1024)) MB"
helper_runs || fail "The recording helper did not survive"
alive "At the end"
echo "The release build recorded a recovered call and wrote its transcripts offline."
