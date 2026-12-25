#!/usr/bin/env bash
# Kish on a simulated watch next to a simulated phone: talk, answers, photo, send a text, open a page, quiet questions, alerts.
# watch.sh out phone.apk watch.apk   (the phone is already running as emulator-5554)
out=$1; mkdir -p "$out"; here=$(cd "$(dirname "$0")" && pwd); pkg=app.hermesglasses; ok=0
P="adb -s emulator-5554"; W="adb -s emulator-5560"
say() { echo "$*" | tee -a "$out/results.txt"; }
pass() { say "PASS $1"; }; fail() { say "FAIL $1"; ok=1; }
shot() { $W exec-out screencap -p > "$out/w-$1.png"; }
image="system-images;android-34;android-wear;x86_64"
tools="$ANDROID_HOME/cmdline-tools/latest/bin"
yes | "$tools/sdkmanager" --install "$image" >/dev/null 2>&1 || say "FAIL no watch image"
echo no | "$tools/avdmanager" create avd -n watch -k "$image" -d wearos_large_round --force >/dev/null 2>&1 || "$tools/avdmanager" list device -c
printf "hw.gyroscope=yes\nhw.accelerometer=yes\n" >> ~/.android/avd/watch.avd/config.ini
nohup "$ANDROID_HOME/emulator/emulator" -avd watch -port 5560 -no-window -no-audio -no-boot-anim -gpu swiftshader_indirect -memory 2048 > "$out/watch-emulator.log" 2>&1 &
for _ in $(seq 150); do [ "$($W shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ] && break; sleep 2; done
[ "$($W shell getprop sys.boot_completed | tr -d '\r')" = 1 ] && pass "watch started" || { fail "the watch didn't start"; tail -20 "$out/watch-emulator.log"; }
$W shell settings put global device_provisioned 1; $W shell settings put secure user_setup_complete 1; $W shell svc power stayon true
$W shell wm size; $W shell wm density

nohup python3 "$here/voice.py" "$out/results.txt" watch > "$out/voice.log" 2>&1 &
$P install -r "$2" >/dev/null || exit 1
for p in READ_CONTACTS CALL_PHONE SEND_SMS RECORD_AUDIO BLUETOOTH_CONNECT BLUETOOTH_SCAN POST_NOTIFICATIONS; do $P shell pm grant $pkg android.permission.$p; done
$P shell content insert --uri content://com.android.contacts/raw_contacts --bind account_type:s:x --bind account_name:s:x
raw=$($P shell content query --uri content://com.android.contacts/raw_contacts --projection _id | tail -1 | sed 's/.*_id=\([0-9]*\).*/\1/')
$P shell "content insert --uri content://com.android.contacts/data --bind raw_contact_id:i:$raw --bind mimetype:s:vnd.android.cursor.item/name --bind data1:s:'Ravi Landlord'"
$P shell "content insert --uri content://com.android.contacts/data --bind raw_contact_id:i:$raw --bind mimetype:s:vnd.android.cursor.item/phone_v2 --bind data1:s:5551234 --bind data2:i:2"
ffmpeg -v error -y -f lavfi -i "testsrc2=size=504x896:rate=24:duration=20" -c:v libx265 -x265-params log-level=error -tag:v hvc1 -pix_fmt yuv420p /tmp/feed.mp4
ffmpeg -v error -y -f lavfi -i "smptebars=size=1080x1440" -frames:v 1 /tmp/photo.png
$P shell am start -W -n $pkg/.MainActivity --es preview http://10.0.2.2:9130 >/dev/null; sleep 3
for f in feed.mp4 photo.png; do $P push /tmp/$f /data/local/tmp/ >/dev/null; $P shell "run-as $pkg cp /data/local/tmp/$f files/"; done
$P shell am start -n $pkg/.MockGlassesActivity >/dev/null; sleep 20
$P shell am start -n $pkg/.TestWatchActivity >/dev/null; sleep 3
$P shell am start -W -n $pkg/.MainActivity --es preview http://10.0.2.2:9130 >/dev/null
adb -s emulator-5554 forward tcp:8796 tcp:8796
logs() { $P logcat -d -s HermesGlasses:I; }
waitlog() { for _ in $(seq "$2"); do logs | grep -q "$1" && return 0; sleep 1; done; return 1; }
$P shell input keyevent KEYCODE_HOME; $P shell am start -W -n $pkg/.MainActivity >/dev/null; waitlog "phase: Ready" 20 && pass "phone stays ready for the watch" || fail "phone not ready for the watch"
espeak-ng -v en-gb -s 150 -w /tmp/a.wav "What time does the shop close today, and is it open tomorrow as well"; ffmpeg -v error -y -i /tmp/a.wav -ar 16000 -ac 1 -f s16le /tmp/words.raw
ffmpeg -v error -y -f lavfi -i "aevalsrc=0.5*sin(2*PI*(900*t-400*cos(2*PI*0.4*t)/(2*PI*0.4))):s=16000:d=6" -ac 1 -f s16le /tmp/siren.raw
for f in words.raw siren.raw; do $P push /tmp/$f /data/local/tmp/ >/dev/null; $P shell "run-as $pkg cp /data/local/tmp/$f files/"; done
sound() { $P shell input keyevent KEYCODE_WAKEUP; $P shell wm dismiss-keyguard; $P shell am start -n $pkg/.TestWatchActivity --es hear $1 >/dev/null; sleep 1; $P shell input keyevent KEYCODE_HOME; $P shell input keyevent KEYCODE_SLEEP; }
$P shell input keyevent KEYCODE_HOME; $P shell input keyevent KEYCODE_SLEEP; sleep 5
$P shell dumpsys power | grep -q "PARTIAL_WAKE_LOCK.*hermesglasses" && fail "keeps the phone awake while ready" || pass "the phone sleeps while ready"

$W install -r "$3" >/dev/null && pass "watch app installs" || fail "watch app doesn't install"
$W shell pm grant $pkg android.permission.POST_NOTIFICATIONS
ui() { $W shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; $W exec-out cat /sdcard/u.xml 2>/dev/null; }
sees() { for _ in $(seq "${3:-20}"); do ui | grep -q "$1" && { pass "$2"; return 0; }; sleep 1; done; fail "$2"; shot "missing-$(echo "$2" | tr -c 'a-z0-9\n' -)"; return 1; }
at() { ui | python3 -c "import re,sys
m=re.search(r'<node[^>]*(?:text|content-desc)=\"$1\"[^>]*bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"',sys.stdin.read())
print((int(m[1])+int(m[3]))//2,(int(m[2])+int(m[4]))//2) if m else None"; }
tap() { for _ in 1 2 3 4 5 6 7 8; do xy=$(at "$1"); [ -n "$xy" ] && [ "$xy" != None ] && { y=${xy#* }; [ "$y" -lt "${2:-400}" ] && { $W shell input tap $xy; return 0; }; }; $W shell input swipe 227 320 227 200 300; sleep 1; done; fail "no button $1"; shot "no-$1"; }
top() { $W shell input swipe 227 120 227 400 150; $W shell input swipe 227 120 227 400 150; sleep 1; }
$W logcat -c
$W shell am start -n $pkg/$pkg.watch.TestPhoneActivity >/dev/null; sleep 2
$W shell am start -W -n $pkg/$pkg.watch.MainActivity >/dev/null; sleep 4
waitlog "watch button: Hello" 15 && pass "the watch says hello" || fail "no hello from the watch"
sees "Hold to listen, tap to talk" "front page is ready"; shot 1-home
$W shell input swipe 227 350 227 80 300; sleep 1; shot 1b-lower; top
$W shell input swipe 227 230 227 60 200; sleep 1; top; waitlog "watch button: Talk" 2 && fail "scrolling over the microphone starts a call" || pass "scrolling over the microphone isn't a press"
tap Talk
waitlog "phase: Talking" 60 && pass "talk button starts a call with the phone's screen off" || fail "talk button"
shot 2-call
sees "Fake answer 1" "the answer is on the wrist" 30; shot 3-answer
for _ in $(seq 40); do grep -q "photo question" "$out/results.txt" && break; sleep 1; done
sleep 3; shot 4-photo; sees "What the glasses saw" "the photo is on the wrist" 10
sees "Text Ravi Landlord?" "a text waits for a yes on the wrist" 50; shot 5-text
[ -z "$($P shell content query --uri content://sms/sent --projection body | grep 'two days late')" ] && pass "nothing is sent before the yes" || fail "sent too early"
tap Send; sleep 3; shot 6-sent
$P shell content query --uri content://sms/sent --projection address:body | grep -q "5551234.*rent will be two days late" && pass "Send on the watch sends the text" || fail "text not sent"
sees "Open on phone" "a booking can be opened from the wrist" 40; shot 7-booking
tap "Stop talking"; for _ in $(seq 30); do grep -q "Stop on the watch ends" "$out/results.txt" && break; sleep 1; done
for _ in $(seq 40); do [ "$(logs | grep -o "phase: [A-Za-z]*" | tail -1)" = "phase: Ready" ] && break; sleep 1; done; $W shell input keyevent KEYCODE_BACK; sleep 1; top
sound words.raw
xy=$(at Talk); $W shell input swipe $xy $xy 9000 & sleep 4; shot 15-holding; wait %% 2>/dev/null || sleep 6
for _ in $(seq 40); do grep -q "^HELD" "$out/results.txt" && break; sleep 1; done; shot 16-held-answer
sees "WHAT TIME DOES THE SHOP CLOSE" "the answer after holding is on the wrist" 10
$W shell input keyevent KEYCODE_BACK; for _ in $(seq 40); do [ "$(logs | grep -o "phase: [A-Za-z]*" | tail -1)" = "phase: Ready" ] && break; sleep 1; done; sound siren.raw
python3 - <<'P' && waitlog "watch button: Listen" 8 && pass "two shakes start listening" || fail "shaking does nothing"
import os, socket, time
s = socket.create_connection(("127.0.0.1", 5560)); time.sleep(0.5); s.recv(9999)
p = os.path.expanduser("~/.emulator_console_auth_token")
s.sendall(("auth " + open(p).read().strip() + "\n").encode()); time.sleep(0.5)
s.sendall(b"sensor status\n"); time.sleep(0.5); print([l for l in s.recv(9999).decode().splitlines() if "gyro" in l])
for i in range(8): s.sendall(f"sensor set gyroscope {9 if i % 2 else -9}:0:0\n".encode()); time.sleep(0.14)
s.sendall(b"sensor set gyroscope 0:0:0\n"); time.sleep(0.3); print(s.recv(9999)[-60:])
P
sleep 3; shot 17-listening
for _ in $(seq 45); do grep -q "names a sound" "$out/results.txt" && break; sleep 1; done; shot 18-sound
sees "WHAT WAS THAT SOUND?" "the sound is named on the wrist" 10
$W shell input keyevent KEYCODE_HOME; sleep 30; waitlog "phase: Ready" 5
before=$(logs | grep -c "watch button: Listen")
$W shell am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n $pkg/$pkg.watch.MainActivity >/dev/null; sleep 4; shot 19-opened
[ "$(logs | grep -c "watch button: Listen")" -gt "$before" ] && pass "opening Kish with a knock-knock starts listening" || fail "opening doesn't listen"
sleep 14; shot 20-nothing-heard
quiet() { $W shell "am start -n $pkg/$pkg.watch.TestPhoneActivity --es ask '$1'" >/dev/null; }
quiet "ಕನ್ನಡ dalli helu"; sees "ನಮಸ್ಕಾರ" "a quiet question is answered in Kannada" 30; shot 8-kannada
quiet "Call Ravi"; sees "Call Ravi Landlord?" "a call waits for a yes" 20; shot 9-call-ravi; tap Cancel; sleep 2; shot 9b-cancelled
$P shell dumpsys telecom | grep -q "tel:5551234\|5551234" && fail "called anyway" || pass "Cancel means no call"
quiet "Set a timer for twenty seconds"; sees "Timer set for 20 seconds" "timer from the watch" 15; $W shell input keyevent KEYCODE_BACK; sleep 1; shot 10-home-timer
$W shell input swipe 227 350 227 80 300; sleep 1; shot 10b-timer
$W shell input keyevent KEYCODE_HOME; sleep 22
$W shell dumpsys notification --noredact | grep -q "timer has finished" && pass "the wrist buzzes when Kish isn't open" || fail "no alert on the watch"; shot 11-alert
$W shell am broadcast -a com.google.android.wearable.app.DEBUG_SURFACE --es operation add-tile --ecn component $pkg/$pkg.watch.TalkTile; sleep 4
$W shell am broadcast -a com.google.android.wearable.app.DEBUG_SYSUI --es operation show-tile --ei index 0; sleep 6; shot 12-tile
# A newer version, fetched by the phone and installed by the watch itself.
code() { $1 shell dumpsys package $pkg | grep -m1 -o "versionCode=[0-9]*" | cut -d= -f2; }
next=$(python3 -c "import json,sys; print(json.load(open(sys.argv[1]))['code'])" "$(dirname "$3")/next/version.json")
mkdir -p /tmp/srv/latest/download /tmp/srv/download/kish-$next; cp "$(dirname "$3")"/next/* /tmp/srv/download/kish-$next/; cp "$(dirname "$3")/next/version.json" /tmp/srv/latest/download/
nohup python3 -m http.server 9140 -d /tmp/srv > "$out/server.log" 2>&1 &
$W shell input keyevent KEYCODE_BACK; $W shell input keyevent KEYCODE_HOME; sleep 2
$W shell appops set $pkg REQUEST_INSTALL_PACKAGES allow
$W shell am start -W -n $pkg/$pkg.watch.MainActivity >/dev/null; sleep 2
$P shell input keyevent KEYCODE_WAKEUP; $P shell wm dismiss-keyguard; $P shell am start -n $pkg/.MainActivity --es updates http://10.0.2.2:9140/ >/dev/null
sees "Update ready" "a new version pops up on the watch" 40; sleep 4; shot 21-update; $P exec-out screencap -p > "$out/p-update.png"
tap Update 420; sleep 2; shot 22-updating
for _ in $(seq 90); do [ "$(code "$W")" = "$next" ] && break; sleep 1; done
[ "$(code "$W")" = "$next" ] && pass "Update on the watch installs the new version" || { fail "the watch is still $(code "$W"), not $next"; shot 23-not-updated; }
$W shell am start -n $pkg/$pkg.watch.TestPhoneActivity >/dev/null; sleep 3; $W shell am start -W -n $pkg/$pkg.watch.MainActivity >/dev/null; sleep 8; shot 24-after-update
ui | grep -q "Update ready" && fail "still offers the version it has" || pass "the new version doesn't offer itself again"
$P shell am start -n $pkg/.MainActivity --ez install true >/dev/null; sleep 6; $P exec-out screencap -p > "$out/p-allow.png"
$P shell appops set $pkg REQUEST_INSTALL_PACKAGES allow; $P shell input keyevent KEYCODE_HOME; sleep 1
$P shell am start -n $pkg/.MainActivity --es updates http://10.0.2.2:9140/ >/dev/null; sleep 4; $P shell am start -n $pkg/.MainActivity --ez install true >/dev/null
for _ in $(seq 90); do [ "$(code "$P")" = "$next" ] && break; sleep 1; done; sleep 4
[ "$(code "$P")" = "$next" ] && pass "Update on the phone installs the new version" || { fail "the phone is still $(code "$P"), not $next"; $P exec-out screencap -p > "$out/p-not-updated.png"; }
$P shell dumpsys notification --noredact | grep -q "Kish is updated to" && pass "says it's updated" || fail "no word after the update"
$P shell am start -W -n $pkg/.TestWatchActivity >/dev/null; $P shell am start -W -n $pkg/.MainActivity --es preview http://10.0.2.2:9130 >/dev/null; sleep 5; $P exec-out screencap -p > "$out/p-after.png"
$W shell am force-stop $pkg; $W shell wm size 432x432; sleep 3 # the 40 mm watch
$W shell am start -n $pkg/$pkg.watch.TestPhoneActivity >/dev/null; sleep 2; $W shell am start -W -n $pkg/$pkg.watch.MainActivity >/dev/null; sleep 4; shot 13-small-home
$W shell input swipe 216 330 216 60 300; $W shell input swipe 216 330 216 60 300; $W shell input swipe 216 330 216 60 300; sleep 1; shot 13b-small-end
quiet "Text the landlord that rent is late"; sees "Text Ravi Landlord?" "fits the 40 mm watch" 20; shot 14-small-text; tap Cancel 400
for d in "$P" "$W"; do $d logcat -d | grep -E "FATAL EXCEPTION|Fatal signal" -A25 | grep -A25 -i hermesglasses; done > "$out/crash.txt"
[ -s "$out/crash.txt" ] && fail "an app crashed" || pass "no crashes on either"
logs | tail -150 > "$out/app.log"; $W logcat -d | grep -i "hermesglasses\|TileService" | tail -60 >> "$out/app.log"
[ $ok = 0 ] && ! grep -q "^FAIL" "$out/results.txt" && say "ALL PASSED" || say "SOMETHING FAILED"
exit 0
