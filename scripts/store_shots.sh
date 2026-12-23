#!/bin/bash
# Play Store screenshots: real screens with example readings on a Pixel-sized emulator (1080 x 2400).
# Run: push a change to this file (or the workflow), then read the images from the run log or its artifact.
# Prints each PNG as base64 between STORE_<name>_START / _END, and saves them to store/ for upload.
set -u
PKG=com.solarwidget.sunsynk
mkdir -p store
adb install -r SolarWidget.apk
adb wait-for-device
adb root >/dev/null 2>&1; sleep 3; adb wait-for-device
# No "isn't responding" pop-ups from a slow first boot; give the launcher time to settle.
adb shell settings put global hide_error_dialogs 1
adb shell input keyevent KEYCODE_HOME
sleep 45

# A fixed, believable time of day (the app's example day follows the clock).
setTime() { adb shell "settings put global auto_time 0; date $1" >/dev/null; }

# A clean status bar.
adb shell settings put global sysui_demo_allowed 1
demo() { adb shell am broadcast -a com.android.systemui.demo -e command "$@" >/dev/null; }
statusBar() {
  demo enter
  demo clock -e hhmm "$1"
  demo battery -e level 100 -e plugged false
  demo network -e wifi show -e level 4 -e fully true
  demo network -e mobile show -e level 4 -e datatype none
  demo notifications -e visible false
}

shot() {  # shot name [keep]   ("keep" leaves the notification shade open)
  sleep 2
  [ "${2:-}" = keep ] || adb shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS >/dev/null 2>&1
  adb exec-out screencap -p > "store/$1.png"
  echo "STORE_$1_START"; base64 -w 20000 "store/$1.png"; echo "STORE_$1_END"
}
start() {  # start [extra args...]
  adb shell am force-stop $PKG
  adb shell am start -W -n $PKG/.MainActivity --ez smokeTest true --ez storeShots true "$@" >/dev/null
  sleep 6
}
adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS || true
adb shell cmd uimode night no

# Late morning: charging from the sun.
setTime 121811302026.00; statusBar 1130
start               # first run saves the store settings (green theme)
start               # second run uses them
shot home
read W H < <(adb shell wm size | grep -o '[0-9]*x[0-9]*' | tail -1 | tr 'x' ' ')
adb shell input swipe $((W / 2)) $((H * 7 / 10)) $((W / 2)) $((H * 3 / 10)) 400; sleep 1
shot home_lower
start --es open forecast; sleep 2; shot forecast
start --es open battery; sleep 2; shot battery
start --es open history; sleep 4; shot history
start --es open widgets; sleep 3; shot widgets
start --es open settings; sleep 2; shot settings
start --es open signin; sleep 2; shot signin

# Google Home: the geyser on spare solar, what it did, its timers and rules (example devices).
start --ez exampleHome true; shot gh_home
adb shell input swipe $((W / 2)) $((H * 6 / 10)) $((W / 2)) $((H * 4 / 10)) 400; sleep 1; shot gh_home_card
start --ez exampleHome true --es open device; sleep 3; shot gh_details
adb shell input swipe $((W / 2)) $((H * 7 / 10)) $((W / 2)) $((H * 3 / 10)) 400; sleep 1; shot gh_details_lower
start --ez exampleHome true --es open timers; sleep 3; shot gh_timers
start --ez exampleHome true --es open rules; sleep 3; shot gh_rules
adb shell am force-stop $PKG; adb shell pm clear $PKG >/dev/null; adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS || true
start; start

# Dark mode, same moment.
adb shell cmd uimode night yes; sleep 2
start; shot dark_home
start --es open history; sleep 4; shot dark_history
adb shell cmd uimode night no; sleep 2

# Evening outage: the countdown notification.
setTime 121819102026.00; statusBar 1910
start --ez smokeOutage true
demo notifications -e visible true
shot outage_home
adb shell cmd statusbar expand-notifications; sleep 3
shot outage keep
adb shell cmd statusbar collapse

demo exit
ls -la store
