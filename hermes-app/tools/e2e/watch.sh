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
sees "Tap to talk" "front page is ready"; shot 1-home
$W shell input swipe 227 350 227 80 300; sleep 1; shot 1b-lower; top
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
$W shell am force-stop $pkg; $W shell wm size 432x432; sleep 3 # the 40 mm watch
$W shell am start -n $pkg/$pkg.watch.TestPhoneActivity >/dev/null; sleep 2; $W shell am start -W -n $pkg/$pkg.watch.MainActivity >/dev/null; sleep 4; shot 13-small-home
$W shell input swipe 216 330 216 60 300; $W shell input swipe 216 330 216 60 300; $W shell input swipe 216 330 216 60 300; sleep 1; shot 13b-small-end
quiet "Text the landlord that rent is late"; sees "Text Ravi Landlord?" "fits the 40 mm watch" 20; shot 14-small-text; tap Cancel 400
for d in "$P" "$W"; do $d logcat -d | grep -E "FATAL EXCEPTION|Fatal signal" -A25 | grep -A25 -i hermesglasses; done > "$out/crash.txt"
[ -s "$out/crash.txt" ] && fail "an app crashed" || pass "no crashes on either"
logs | tail -150 > "$out/app.log"; $W logcat -d | grep -i "hermesglasses\|TileService" | tail -60 >> "$out/app.log"
[ $ok = 0 ] && ! grep -q "^FAIL" "$out/results.txt" && say "ALL PASSED" || say "SOMETHING FAILED"
exit 0
