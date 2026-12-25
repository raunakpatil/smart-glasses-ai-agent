#!/usr/bin/env bash
# Runs the app on an emulator: screens, waiting for the wake phrase, a whole call, hang-up. Pictures and results go to $1.
out=$1; mkdir -p "$out"; here=$(cd "$(dirname "$0")" && pwd); pkg=app.hermesglasses; ok=0
say() { echo "$*" | tee -a "$out/results.txt"; }
shot() { adb exec-out screencap -p > "$out/$1.png"; }
seen() { adb logcat -d -s HermesGlasses:I | grep -q "phase: $1"; }
phase() { adb logcat -d -s HermesGlasses:I | grep -o "phase: [A-Za-z]*" | tail -1; }
await() { for _ in $(seq "$2"); do [ "$(phase)" = "phase: $1" ] && { say "PASS reached $1"; return 0; }; sleep 1; done; say "FAIL never reached $1 (last $(phase))"; ok=1; }
open() { adb shell am start -W -n $pkg/.MainActivity "$@" >/dev/null; sleep 3; }

nohup python3 "$here/voice.py" "$out/results.txt" > "$out/voice.log" 2>&1 & voice=$!

# Processor time the app uses, in seconds per minute, in the version before ($3) and this one.
cpu() { p=$(adb shell pidof $pkg | tr -d '\r'); adb shell cat /proc/$p/stat | awk '{print $14+$15}'; }
frames() { adb shell dumpsys gfxinfo $pkg | grep -m1 "Total frames rendered" | grep -o "[0-9]*"; }
measure() { a=$(cpu); f=$(frames); sleep 40; b=$(cpu); g=$(frames); python3 -c "print('POWER $1 $2: %.1f s of processor time a minute, %.0f frames a second' % (($b-$a)/100*1.5, (${g:-0}-${f:-0})/40))" | tee -a "$out/power.txt"; }
espeak-ng -v en-gb -s 150 -w /tmp/t.wav "So we went down to the shops and then the weather turned, so I said to him let's just wait here for a while and see what happens. $(printf 'And after that we talked about the cricket and who might win this summer. %.0s' $(seq 14))"
ffmpeg -v error -y -i /tmp/t.wav -t 60 -ar 16000 -ac 1 -f s16le /tmp/talk.raw
for v in before now; do
  apk=$2; [ $v = before ] && apk=$3
  [ -f "$apk" ] || continue
  adb install -r "$apk" >/dev/null || continue
  for p in RECORD_AUDIO BLUETOOTH_CONNECT BLUETOOTH_SCAN POST_NOTIFICATIONS; do adb shell pm grant $pkg android.permission.$p; done
  open --es preview http://10.0.2.2:9130; sleep 12; measure $v "app open"
  [ $v = now ] && { sleep 15; measure $v "app open, untouched for a minute"; }
  adb shell am force-stop $pkg
  open --es preview http://10.0.2.2:9130 --ez wake true --es ear Phone; sleep 12
  adb shell input keyevent KEYCODE_HOME; adb shell input keyevent KEYCODE_SLEEP; sleep 5; measure $v "waiting in a quiet room, screen off"
  adb shell input keyevent KEYCODE_WAKEUP; adb shell wm dismiss-keyguard
  adb push /tmp/talk.raw /data/local/tmp/ >/dev/null; adb shell "run-as $pkg cp /data/local/tmp/talk.raw files/"
  open --es hear talk.raw; adb shell input keyevent KEYCODE_HOME; adb shell input keyevent KEYCODE_SLEEP; sleep 3; measure $v "waiting while people talk nonstop, screen off"
  adb shell input keyevent KEYCODE_WAKEUP; adb shell wm dismiss-keyguard
  adb shell am force-stop $pkg
  if [ $v = now ]; then
    open --es preview http://10.0.2.2:9130 --ez wake true --es ear Glasses; sleep 6; shot 9-resting
    adb shell input keyevent KEYCODE_HOME; adb shell input keyevent KEYCODE_SLEEP; sleep 5; measure $v "resting, glasses off"
    adb logcat -d -s HermesGlasses:I | grep -q "resting: NoGlasses" && say "PASS rests without glasses" || { say "FAIL doesn't rest without glasses"; ok=1; }
    adb shell dumpsys power | grep -q "PARTIAL_WAKE_LOCK.*hermesglasses:listening" && { say "FAIL keeps the phone awake while resting"; ok=1; } || say "PASS lets the phone sleep while resting"
    adb shell input keyevent KEYCODE_WAKEUP; adb shell wm dismiss-keyguard
  fi
  adb uninstall $pkg >/dev/null
done

adb install -r "$2" || exit 1
adb logcat -c
open; shot 1-sign-in
adb shell am force-stop $pkg
for p in READ_CONTACTS CALL_PHONE SEND_SMS RECORD_AUDIO BLUETOOTH_CONNECT BLUETOOTH_SCAN POST_NOTIFICATIONS; do adb shell pm grant $pkg android.permission.$p; done
open --es preview http://10.0.2.2:9130; sleep 4; shot 2-home
adb shell input swipe 500 1700 500 300 300; sleep 2; shot 2b-home-lower
for tab in Modes Memory Devices Keys; do adb shell am force-stop $pkg; open --es preview http://10.0.2.2:9130 --es tab $tab; sleep 2; shot 3-$tab
  adb shell input swipe 500 1700 500 300 300; sleep 2; shot 3-$tab-lower; done
adb shell input swipe 500 1700 500 100 200; adb shell am force-stop $pkg
open --es preview http://10.0.2.2:9130 --ez wake true --es ear Phone
await Waiting 60; shot 6-waiting
ffmpeg -v error -y -f lavfi -i "testsrc2=size=504x896:rate=24:duration=20" -c:v libx265 -x265-params log-level=error -tag:v hvc1 -pix_fmt yuv420p /tmp/feed.mp4
ffmpeg -v error -y -f lavfi -i "smptebars=size=1080x1440" -frames:v 1 /tmp/photo.png
for f in feed.mp4 photo.png; do adb push /tmp/$f /data/local/tmp/ >/dev/null; adb shell "run-as $pkg cp /data/local/tmp/$f files/"; done
mock() { adb shell am start -n $pkg/.MockGlassesActivity $2 >/dev/null; for _ in $(seq 60); do n=$(adb logcat -d -s HermesGlasses:I | grep -c "mock photo"); [ "$n" -ge "$3" ] && break; sleep 1; done
  adb exec-out run-as $pkg cat files/taken.jpg > "$out/$1.jpg"
  adb logcat -d -s HermesGlasses:I | grep "mock photo" | tail -1 | grep -q "photo ok" && say "PASS $1" || { say "FAIL $1"; ok=1; }; }
mock photo-from-simulated-glasses "" 1
adb shell content insert --uri content://com.android.contacts/raw_contacts --bind account_type:s:x --bind account_name:s:x
raw=$(adb shell content query --uri content://com.android.contacts/raw_contacts --projection _id | tail -1 | sed 's/.*_id=\([0-9]*\).*/\1/')
adb shell "content insert --uri content://com.android.contacts/data --bind raw_contact_id:i:$raw --bind mimetype:s:vnd.android.cursor.item/name --bind data1:s:'Ravi Landlord'"
adb shell "content insert --uri content://com.android.contacts/data --bind raw_contact_id:i:$raw --bind mimetype:s:vnd.android.cursor.item/phone_v2 --bind data1:s:5551234 --bind data2:i:2"
adb shell input keyevent KEYCODE_HOME; adb shell input keyevent KEYCODE_SLEEP; sleep 5
[ "$(phase)" = "phase: Waiting" ] && say "PASS still listening with the screen off" || { say "FAIL stopped listening with the screen off"; ok=1; }
adb shell input keyevent KEYCODE_WAKEUP; adb shell wm dismiss-keyguard; sleep 1
for f in "ordinary:hey kids dinner is ready, okay cash or card" "wake:hey kish"; do
  espeak-ng -v en-gb -s 150 -w /tmp/a.wav "${f#*:}"; ffmpeg -v error -y -i /tmp/a.wav -af "adelay=500,apad=pad_dur=1" -ar 16000 -ac 1 -f s16le "/tmp/${f%%:*}.raw"
  adb push "/tmp/${f%%:*}.raw" /data/local/tmp/ >/dev/null; adb shell "run-as $pkg cp /data/local/tmp/${f%%:*}.raw files/"
done
open --es hear ordinary.raw; sleep 12
adb logcat -d -s HermesGlasses:I | grep -q "phase: Connecting" && { say "FAIL woke up on ordinary talk"; ok=1; } || say "PASS ignores ordinary talk"
open --es hear wake.raw
for _ in $(seq 60); do seen Talking && break; sleep 1; done
seen Talking && say "PASS heard Hey Kish" || { say "FAIL did not hear Hey Kish"; ok=1; }; shot 7-call; sleep 8; shot 7b-call
for _ in $(seq 500); do grep -q "WATCHED\|DONE" "$out/results.txt" && break; sleep 1; done
adb logcat -d -s HermesGlasses:I | grep -q "watch: seen" && say "PASS saw the bus" || { sleep 5; adb logcat -d -s HermesGlasses:I | grep -q "watch: seen" && say "PASS saw the bus" || { say "FAIL never saw the bus"; ok=1; }; }
adb shell dumpsys notification --noredact > "$out/notes.txt"
grep -q "Your bus is here" "$out/notes.txt" && say "PASS told about the bus" || { say "FAIL not told about the bus"; ok=1; }
grep -q "Finish your booking" "$out/notes.txt" && say "PASS booking is on the phone" || { say "FAIL no booking link"; ok=1; }
rm "$out/notes.txt"
adb shell content query --uri content://sms/sent --projection address:body | grep -q "5551234.*Rent is two days late, sorry" && say "PASS text really went out" || { say "FAIL text not sent"; adb shell content query --uri content://sms --projection address:body:type; ok=1; }
await Waiting 40
open --es hear wake.raw
for _ in $(seq 200); do grep -q DONE "$out/results.txt" && break; sleep 1; done
shot 8-after-call
wait $voice || ok=1
await Waiting 40
adb shell dumpsys notification --noredact | grep -q "timer has finished" && say "PASS timer rang" || { say "FAIL timer didn't ring"; ok=1; }
if adb logcat -d | grep -E "FATAL EXCEPTION|Fatal signal" -A25 | grep -B2 -A25 -i "hermesglasses" > "$out/crash.txt"; then say "FAIL the app crashed"; ok=1; else say "PASS no crashes"; fi
adb logcat -d -s HermesGlasses:I | tail -300 > "$out/app.log"
[ $ok = 0 ] && say "ALL PASSED" || say "SOMETHING FAILED"
exit 0
