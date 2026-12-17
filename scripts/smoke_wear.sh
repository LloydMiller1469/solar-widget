#!/usr/bin/env bash
# Watch check: installs the watch app on a Wear OS emulator with example readings, opens its screen,
# shows both tiles, fails on any crash and prints screenshots as base64.
APK=wear/build/outputs/apk/release/wear-release.apk
PKG=com.solarwidget.sunsynk
adb install -r "$APK" || { echo "::error::Watch app didn't install"; exit 1; }
adb logcat -c
FAIL=0

crashed() {
  if adb logcat -d | grep -q "FATAL EXCEPTION"; then
    echo "::error::The watch app crashed ($1)"
    adb logcat -d | grep -A 40 "FATAL EXCEPTION"
    return 0
  fi
  return 1
}
shot() {
  adb exec-out screencap -p > "shot_$1.png"
  echo "SCREENSHOT_${1}_START"
  base64 -w0 "shot_$1.png"
  echo
  echo "SCREENSHOT_${1}_END"
}

adb shell am start -W -n $PKG/com.solarwidget.wear.MainActivity --ez smokeTest true
sleep 8
crashed "watch screen" && FAIL=1
shot WatchApp

for TILE in BatteryTileService ForecastTileService; do
  OUT=$(adb shell am broadcast -a com.google.android.wearable.app.DEBUG_SURFACE \
    --es operation add-tile --ecn component $PKG/com.solarwidget.wear.$TILE)
  echo "$OUT"
  IDX=$(echo "$OUT" | grep -o 'Index=\[[0-9]*\]' | grep -o '[0-9]*' | head -1)
  if [ -n "$IDX" ]; then
    adb shell am broadcast -a com.google.android.wearable.app.DEBUG_SYSUI --es operation show-tile --ei index $IDX
  fi
  sleep 6
  crashed "$TILE" && FAIL=1
  shot "Watch$TILE"
done
exit $FAIL
