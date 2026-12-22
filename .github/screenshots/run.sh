#!/usr/bin/env bash
# The README's screenshots in the emulator, with music by artists who share it
# under Creative Commons Attribution only (see ARTISTS). Needs a running
# emulator and a debug build; the pictures go to shots/.
set -u
cd "$(dirname "$0")/../.."
mkdir -p shots
APP=app.kultr.dl.debug
ACTIVITY=$APP/app.kultr.dl.KultrDLActivity
ARTISTS="Kevin MacLeod|Scott Buckley|Josh Woodward|Chris Zabriskie|Broke For Free|Kai Engel"

step() {
  adb shell "run-as $APP rm -f files/kultrdl-shot-done"
  adb shell am broadcast -n "$APP/app.kultr.dl.ScreenshotDriver" --es step "$1" --es arg "'${2:-}'" > /dev/null
  DONE=""
  for _ in $(seq 1 200); do
    DONE=$(adb shell "run-as $APP cat files/kultrdl-shot-done 2>/dev/null" | tr -d '\r')
    [ -n "$DONE" ] && break
    sleep 0.3
  done
  echo "$1 ${2:-}: ${DONE:-timed out}" | tee -a shots/log.txt
}
shot() {
  sleep "${2:-3}"
  adb exec-out screencap -p > "shots/$1.png"
}
# Tap the first node whose content-desc or text is exactly $1.
tap() {
  adb shell uiautomator dump --windows /sdcard/ui.xml > /dev/null 2>&1 || adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1
  adb pull /sdcard/ui.xml shots/ui.xml > /dev/null 2>&1 || return 1
  set -- $(grep -o "\(content-desc\|text\)=\"$1\"[^>]*bounds=\"\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]\"" shots/ui.xml \
    | head -1 | grep -o 'bounds="[^"]*"' | grep -o '[0-9]\+' | tr '\n' ' ')
  [ $# -ge 4 ] || return 1
  adb shell input tap $(( ($1 + $3) / 2 )) $(( ($2 + $4) / 2 ))
}

APK=$(ls app/build/outputs/apk/debug/*x86_64*debug.apk | head -1)
adb install -r -g "$APK"
adb shell settings put global hide_error_dialogs 1
adb shell settings put global sysui_demo_allowed 1
demo() { adb shell am broadcast -a com.android.systemui.demo -e command "$@" > /dev/null; }
demo enter
demo clock -e hhmm 0941
demo battery -e level 100 -e plugged false
demo network -e wifi show -e level 4 -e mobile show -e datatype none -e level 4
demo notifications -e visible false
adb shell cmd uimode night no
adb logcat -c

adb shell am start -W -n "$ACTIVITY" > /dev/null
for _ in $(seq 1 120); do
  adb logcat -d | grep -q -E "yt-dlp runs:|yt-dlp failed to start|yt-dlp doesn't run" && break
  sleep 2
done
step only "$ARTISTS"
shot home 4

adb shell am start -n "$ACTIVITY" --es kultrdl.screenshot_search "'Scott Buckley'" > /dev/null
shot search 15
adb shell am start -n "$ACTIVITY" --es kultrdl.screenshot_search "'Kevin MacLeod'" > /dev/null
shot search-2 15

step play "Scott Buckley"
sleep 15
adb shell am start -n "$ACTIVITY" --ez kultrdl.open_player true > /dev/null
shot player 6
adb shell input keyevent 4
sleep 2
tap Library && shot library 4
tap Downloads && shot downloads 4
tap Settings && shot settings 4

adb shell cmd uimode night yes
sleep 3
tap Home && shot dark-home 4
adb shell am start -n "$ACTIVITY" --es kultrdl.screenshot_search "'Scott Buckley'" > /dev/null
shot dark-search 15
adb shell am start -n "$ACTIVITY" --ez kultrdl.open_player true > /dev/null
shot dark-player 6

adb logcat -d -s KultrDLShots:* KultrDL:* AndroidRuntime:E > shots/logcat.txt 2>&1 || true
