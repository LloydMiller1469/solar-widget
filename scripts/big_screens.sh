#!/bin/bash
# Tablet and foldable check: real screens with example readings. Usage: big_screens.sh tablet|fold
# (big-screen run 3)
# Prints each PNG as base64 between BIG_<name>_START / _END, and saves them to big/.
set -u
KIND=${1:-tablet}
PKG=com.solarwidget.sunsynk
mkdir -p big
adb install -r SolarWidget.apk
adb wait-for-device
adb shell settings put global hide_error_dialogs 1
adb shell input keyevent KEYCODE_HOME
sleep 40
adb shell settings put global sysui_demo_allowed 1
demo() { adb shell am broadcast -a com.android.systemui.demo -e command "$@" >/dev/null; }
demo enter; demo clock -e hhmm 1130; demo battery -e level 100 -e plugged false; demo notifications -e visible false
adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS || true

FAIL=0
crashed() { if adb logcat -d -b crash | grep -q "$PKG"; then echo "::error::App crashed: $1"; adb logcat -d -b crash | tail -40; adb logcat -c -b crash; return 0; fi; return 1; }
shot() {
  sleep 2
  adb shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS >/dev/null 2>&1
  adb exec-out screencap -p > "big/$1.png"
  echo "BIG_$1_START"; base64 -w 20000 "big/$1.png"; echo "BIG_$1_END"
}
# Turn the screen (0 natural, 1 a quarter turn) and wait for it to settle.
rotate() {
  adb shell settings put system accelerometer_rotation 0
  adb shell cmd window user-rotation lock "$1" 2>/dev/null || adb shell wm user-rotation lock "$1" 2>/dev/null || adb shell settings put system user_rotation "$1"
  sleep 4
  adb shell dumpsys window displays | grep -m1 -o "mCurrentRotation=[A-Z_0-9]*" || true
}
start() {
  adb shell am force-stop $PKG
  adb shell am start -W -n $PKG/.MainActivity --ez smokeTest true --ez storeShots true "$@" >/dev/null
  sleep 6
}
adb logcat -c -b crash
start; start
crashed "home" && FAIL=1; shot ${KIND}_home
start --es open history; sleep 4; crashed "history" && FAIL=1; shot ${KIND}_history
start --es open settings; sleep 2; crashed "settings" && FAIL=1; shot ${KIND}_settings
start --es open battery; sleep 3; crashed "battery panel" && FAIL=1; shot ${KIND}_battery
start --es open forecast; sleep 3; crashed "forecast panel" && FAIL=1; shot ${KIND}_forecast
start --es open widgets; sleep 3; crashed "widgets" && FAIL=1; shot ${KIND}_widgets

if [ "$KIND" = phone ]; then
  # A phone turned sideways: every screen in landscape.
  rotate 1
  start; crashed "landscape home" && FAIL=1; shot phone_land_home
  adb shell input swipe 1200 800 1200 300 400; sleep 1; shot phone_land_home_lower
  start --es open history; sleep 4; crashed "landscape history" && FAIL=1; shot phone_land_history
  start --es open settings; sleep 2; crashed "landscape settings" && FAIL=1; shot phone_land_settings
  start --es open battery; sleep 3; crashed "landscape battery" && FAIL=1; shot phone_land_battery
  start --es open forecast; sleep 3; crashed "landscape forecast" && FAIL=1; shot phone_land_forecast
  start --es open signin; sleep 2; crashed "landscape sign-in" && FAIL=1; shot phone_land_signin
  rotate 0
elif [ "$KIND" = tablet ]; then
  # Upright
  rotate 1
  start; crashed "portrait" && FAIL=1; shot tablet_portrait
  rotate 0
else
  # Unfolded (above), then folded to the cover screen, then table-top.
  adb emu fold; sleep 5
  start; crashed "folded" && FAIL=1; shot fold_cover
  adb emu unfold; sleep 5
  start --es open history; sleep 3
  adb emu fold; sleep 4
  crashed "fold while open" && FAIL=1; shot fold_cover_history_kept
  adb emu unfold; sleep 4
  start --ez tabletop true; sleep 3; crashed "table-top" && FAIL=1; shot fold_tabletop
fi
demo exit
exit $FAIL
