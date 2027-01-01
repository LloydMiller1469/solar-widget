#!/usr/bin/env bash
# Opens the app on the emulator, taps every tab, fails on any crash, prints screenshots as base64.
APK=app/build/outputs/apk/release/app-release.apk
PKG=com.solarwidget.sunsynk
adb install -r "$APK"
adb logcat -c
FAIL=0

# Home-screen widgets only allow certain views: a plain <View> or <Space> makes the whole widget fail to load.
for f in app/src/main/res/layout/widget_*.xml; do
  if grep -qE '<(View|Space)[[:space:]>/]' "$f"; then echo "::error::$f uses a view home-screen widgets don't allow"; FAIL=1; fi
done

crashed() {
  if adb logcat -d | grep -q "FATAL EXCEPTION"; then
    echo "::error::The app crashed ($1)"
    adb logcat -d | grep -A 40 "FATAL EXCEPTION"
    return 0
  fi
  return 1
}

shot() {
  adb exec-out screencap -p > "shot_$1.png"
  echo "SCREENSHOT_${1}_START"
  base64 -w 20000 "shot_$1.png"
  echo
  echo "SCREENSHOT_${1}_END"
}


# Taps the first view whose text or description matches; prints nothing if it isn't on screen.
tapText() {
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null
  adb pull /sdcard/ui.xml ui.xml >/dev/null
  XY=$(python3 - "$1" <<'PY'
import re, sys
want = sys.argv[1]
xml = open("ui.xml", encoding="utf-8").read()
for m in re.finditer(r'<node [^>]*>', xml):
    n = m.group(0)
    if f'text="{want}"' in n or f'content-desc="{want}"' in n or (want.startswith("id/") and f':{want}"' in n):
        b = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', n)
        if b:
            x1, y1, x2, y2 = map(int, b.groups())
            print((x1 + x2) // 2, (y1 + y2) // 2)
            break
PY
)
  if [ -n "$XY" ]; then adb shell input tap $XY; return 0; fi
  echo "(couldn't find \"$1\" on screen)"; return 1
}

read W H < <(adb shell wm size | grep -o '[0-9]*x[0-9]*' | tail -1 | tr 'x' ' ')
X=$((W / 2)); Y1=$((H * 7 / 10)); Y2=$((H * 3 / 10))

# 1. Normal launch (signed out -> sign-in screen)
adb shell am start -W -n $PKG/.MainActivity
sleep 8
crashed "launch" && FAIL=1
shot signin
tapText "Victron VRM" && sleep 2 && { crashed "victron sign-in" && FAIL=1; shot SignInVictron; }
tapText "Growatt" && sleep 2 && { crashed "growatt sign-in" && FAIL=1; shot SignInGrowatt; }
# Signing in with made-up details should fail politely, not crash
tapText "Victron VRM"; sleep 1
adb shell input swipe $X $Y1 $X $Y2 300; sleep 1
tapText "id/signPassword" && adb shell input text "not-a-real-token" && adb shell input keyevent KEYCODE_BACK
sleep 1; tapText "id/signIn"; sleep 10
crashed "victron bad token" && FAIL=1
adb shell input swipe $X $Y1 $X $Y2 300; sleep 1
shot SignInVictronError
adb shell input swipe $X $Y2 $X $Y1 300; adb shell input swipe $X $Y2 $X $Y1 300; sleep 1
tapText "Growatt"; sleep 1
adb shell input swipe $X $Y1 $X $Y2 300; sleep 1
tapText "id/signEmail" && adb shell input text "solarglance-test" && adb shell input keyevent KEYCODE_BACK
tapText "id/signPassword" && adb shell input text "wrong-password" && adb shell input keyevent KEYCODE_BACK
sleep 1; tapText "id/signIn"; sleep 12
crashed "growatt bad password" && FAIL=1
adb shell input swipe $X $Y1 $X $Y2 300; sleep 1
shot SignInGrowattError

# 2. Launch in test mode so the tabs are visible, then tap each one
adb shell am force-stop $PKG
adb shell am start -W -n $PKG/.MainActivity --ez smokeTest true
sleep 6
crashed "home" && FAIL=1
for TAB in History Widgets Settings Home; do
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null
  adb pull /sdcard/ui.xml ui.xml >/dev/null
  XY=$(python3 - "$TAB" <<'PY'
import re, sys
tab = sys.argv[1]
xml = open("ui.xml", encoding="utf-8").read()
for m in re.finditer(r'<node [^>]*>', xml):
    n = m.group(0)
    if f'text="{tab}"' in n or f'content-desc="{tab}"' in n:
        b = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', n)
        if b:
            x1, y1, x2, y2 = map(int, b.groups())
            print((x1 + x2) // 2, (y1 + y2) // 2)
            break
PY
)
  if [ -z "$XY" ]; then echo "::error::Couldn't find the $TAB tab"; FAIL=1; continue; fi
  adb shell input tap $XY
  sleep 5
  crashed "$TAB tab" && { FAIL=1; break; }
  shot "$TAB"
done

# 3. Scroll Home and the Widgets tab to see the lower parts (coordinates from the screen size)
adb shell input swipe $X $Y1 $X $Y2 500
sleep 2
shot HomeLower
adb shell input swipe $X $Y1 $X $Y2 500
sleep 2
shot HomeBottom
adb shell uiautomator dump /sdcard/ui.xml >/dev/null
adb pull /sdcard/ui.xml ui.xml >/dev/null
FC=$(python3 -c "
import re
xml=open('ui.xml',encoding='utf-8').read()
for m in re.finditer(r'<node [^>]*>', xml):
    n=m.group(0)
    if 'text=\"Details\"' in n:
        b=re.search(r'bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"', n)
        if b:
            x1,y1,x2,y2=map(int,b.groups()); print((x1+x2)//2,(y1+y2)//2); break
")
if [ -n "$FC" ]; then
  adb shell input tap $FC; sleep 3
  crashed "forecast panel" && FAIL=1
  shot Forecast
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null
  adb pull /sdcard/ui.xml ui.xml >/dev/null
  TD=$(python3 -c "
import re
xml=open('ui.xml',encoding='utf-8').read()
for m in re.finditer(r'<node [^>]*>', xml):
    n=m.group(0)
    if 'content-desc=\"Today,' in n:
        b=re.search(r'bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"', n)
        if b:
            x1,y1,x2,y2=map(int,b.groups()); print((x1+x2)//2,(y1+y2)//2); break
")
  if [ -n "$TD" ]; then adb shell input tap $TD; sleep 2; crashed "forecast today" && FAIL=1; shot ForecastToday; fi
  adb shell input keyevent KEYCODE_BACK; sleep 1
fi
adb shell uiautomator dump /sdcard/ui.xml >/dev/null
adb pull /sdcard/ui.xml ui.xml >/dev/null
XY=$(python3 -c "
import re
xml=open('ui.xml',encoding='utf-8').read()
for m in re.finditer(r'<node [^>]*>', xml):
    n=m.group(0)
    if 'content-desc=\"Widgets\"' in n or 'text=\"Widgets\"' in n:
        b=re.search(r'bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"', n)
        if b:
            x1,y1,x2,y2=map(int,b.groups()); print((x1+x2)//2,(y1+y2)//2); break
")
if [ -n "$XY" ]; then
  adb shell input tap $XY; sleep 3
  for i in 1 2 3 4 5 6; do adb shell input swipe $X $Y1 $X $Y2 500; sleep 2; shot "WidgetsLower$i"; done
  crashed "Widgets scroll" && FAIL=1
fi
# 4. History: swipe to the day before (compare with yesterday is on in test mode)
adb shell am force-stop $PKG
adb shell am start -W -n $PKG/.MainActivity --ez smokeTest true --es open history
sleep 5
crashed "history shortcut" && FAIL=1
shot HistoryOpen
adb shell input swipe $((W / 5)) $((H * 2 / 10)) $((W * 4 / 5)) $((H * 2 / 10)) 150
sleep 3
crashed "history swipe" && FAIL=1
shot HistorySwiped
tapText "Month" && sleep 4 && { crashed "history month" && FAIL=1; shot HistoryMonth; adb shell input swipe $((W / 2)) $((H * 7 / 10)) $((W / 2)) $((H * 3 / 10)) 400; sleep 1; shot HistoryMonthLower; }

# 4b. The battery panel (tap Battery in Live)
adb shell am force-stop $PKG
adb shell am start -W -n $PKG/.MainActivity --ez smokeTest true --es open battery
sleep 5
crashed "battery panel" && FAIL=1
shot BatteryPanel
# What the battery chart holds (its screen-reader text lists every line, dashed estimates included).
adb shell uiautomator dump /sdcard/ui.xml >/dev/null
adb shell cat /sdcard/ui.xml | grep -o 'content-desc="Chart\.[^"]*"' | sed 's/^/BATTERY_CHART: /'
adb shell date

# 4c. The sky behind Home at set times and weather
skyshot() {
  adb shell am force-stop $PKG
  adb shell am start -W -n $PKG/.MainActivity --ez smokeTest true --ef skyHour $2 --es skyWeather $3
  sleep 4
  crashed "sky $1" && FAIL=1
  shot $1
}
skyshot SkyDawn 5.75 CLEAR
skyshot SkyMorning 9.5 PARTLY
skyshot SkyCloudy 13 CLOUDY
skyshot SkyStorm 16.2 STORM
skyshot SkySunset 18.8 PARTLY
skyshot SkyNight 22 CLEAR
skyshot SkyNightRain 23 RAIN
# The battery's cut-off on the night arc, and a storm later today
adb shell am force-stop $PKG
adb shell am start -W -n $PKG/.MainActivity --ez smokeTest true --ef skyHour 22 --es skyWeather CLEAR --ef skyBattEnd 4.17
sleep 4; crashed "sky battery" && FAIL=1; shot SkyNightBattery
adb shell am force-stop $PKG
adb shell am start -W -n $PKG/.MainActivity --ez smokeTest true --ef skyHour 13.5 --es skyWeather CLOUDY --es skyStorm 15-18
sleep 4; crashed "sky storm" && FAIL=1; shot SkyStormLater
# The setup card, opened
adb shell input swipe $X $Y1 $X $((H * 45 / 100)) 500; sleep 1
tapText "Finish setting up" >/dev/null; sleep 1; shot SetupOpen
# Sideways
adb shell settings put system accelerometer_rotation 0
adb shell settings put system user_rotation 1; sleep 3
adb shell am force-stop $PKG
adb shell am start -W -n $PKG/.MainActivity --ez smokeTest true --ef skyHour 11.5 --es skyWeather PARTLY
sleep 4; crashed "landscape" && FAIL=1; shot Landscape
adb shell settings put system user_rotation 0; sleep 2
adb shell input swipe $X $Y1 $X $((H * 45 / 100)) 500; sleep 1
shot SkyScrolled

# 5. App shortcut to the forecast panel
adb shell am force-stop $PKG
adb shell am start -W -n $PKG/.MainActivity --ez smokeTest true --es open forecast
sleep 5
crashed "forecast shortcut" && FAIL=1
shot ShortcutForecast

# 6. A grid outage: the countdown notification, then the Quick Settings tile
adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS || true
adb shell am force-stop $PKG
adb shell am start -W -n $PKG/.MainActivity --ez smokeTest true --ez smokeOutage true
sleep 5
crashed "outage" && FAIL=1
shot OutageHome
adb shell cmd statusbar expand-notifications; sleep 3
shot OutageNotification
adb shell cmd statusbar collapse; sleep 1
# Put the tile first so it's on the first page
adb shell settings put secure sysui_qs_tiles "custom($PKG/.SolarTile),internet,bt,flashlight" || true
sleep 2
adb shell cmd statusbar expand-settings; sleep 2
adb shell input swipe $((W / 5)) $((H / 3)) $((W * 4 / 5)) $((H / 3)) 200; sleep 1
adb shell input swipe $((W / 5)) $((H / 3)) $((W * 4 / 5)) $((H / 3)) 200; sleep 2
crashed "quick settings tile" && FAIL=1
shot QuickTile
adb shell cmd statusbar collapse
adb shell dumpsys notification | grep -A3 "pkg=$PKG" | head -20

# 7. Home: the setup checklist, then Customise Home
adb shell am force-stop $PKG
adb shell am start -W -n $PKG/.MainActivity --ez smokeTest true
sleep 5
shot Checklist
for i in 1 2 3 4 5 6 7; do adb shell input swipe $X $Y1 $X $Y2 200; done; sleep 1
if tapText "Customise Home"; then sleep 2; crashed "customise" && FAIL=1; shot Customise
  tapText "One row" && sleep 1 && shot CustomiseOneRow
  adb shell input keyevent KEYCODE_BACK; sleep 1
  # Reopen the app: Home now has the one-row Live diagram (left on for the dark mode shots too)
  adb shell am force-stop $PKG
  adb shell am start -W -n $PKG/.MainActivity --ez smokeTest true
  sleep 4
  adb shell input swipe $X $Y1 $X $Y2 400; sleep 1
  adb shell input swipe $X $Y1 $X $((H / 2)) 400; sleep 1
  crashed "one-row live" && FAIL=1
  shot HomeOneRow
fi

# 8. Settings sections, the battery section and its help
tapText "Settings"; sleep 2
shot SettingsSections
# The app's own theme: switch to Dark (the screen redraws and the section stays open), then back
tapText "Appearance" && sleep 2 && {
  adb shell input swipe 160 520 160 300 400; sleep 1
  tapText "Dark"; sleep 4; crashed "app theme" && FAIL=1; shot AppThemeDark
  tapText "Match phone"; sleep 4; shot AppThemePhone; tapText "Appearance"; sleep 1; }
tapText "Battery" && sleep 2 && shot SettingsBattery
tapText "What should I enter?" && sleep 2 && { crashed "battery help" && FAIL=1; shot BatteryHelp; adb shell input keyevent KEYCODE_BACK; sleep 1; }
tapText "Battery"; sleep 1
tapText "About and updates" && sleep 2 && { adb shell input swipe $X $Y1 $X $Y2 300; sleep 1; shot SettingsAbout; }
crashed "settings sections" && FAIL=1

# 9. A widget's own settings screen
adb shell am start -W -n $PKG/.WidgetConfigActivity --ez smokeTest true
sleep 4
crashed "widget settings" && FAIL=1
shot WidgetConfig
adb shell input keyevent KEYCODE_BACK

# 10. Dark mode, then large text
adb shell cmd uimode night yes; sleep 2
adb shell am force-stop $PKG
adb shell am start -W -n $PKG/.MainActivity --ez smokeTest true
sleep 5
crashed "dark mode" && FAIL=1
shot DarkHome
adb shell am force-stop $PKG
adb shell am start -W -n $PKG/.MainActivity --ez smokeTest true --ef skyHour 10 --es skyWeather PARTLY
sleep 4; shot DarkSkyDay
adb shell am force-stop $PKG
adb shell am start -W -n $PKG/.MainActivity --ez smokeTest true --ef skyHour 16.2 --es skyWeather STORM
sleep 4; shot DarkSkyStorm
adb shell am force-stop $PKG
adb shell am start -W -n $PKG/.MainActivity --ez smokeTest true
sleep 5
adb shell input swipe $X $Y1 $X $Y2 400; sleep 1
adb shell input swipe $X $Y1 $X $((H / 2)) 400; sleep 1
shot DarkHomeLower
adb shell input swipe $X $Y2 $X $Y1 300; adb shell input swipe $X $Y2 $X $Y1 300; sleep 1
tapText "History"; sleep 4; shot DarkHistory
tapText "Settings"; sleep 2; tapText "Alerts"; sleep 2; shot DarkSettings
adb shell cmd uimode night no
adb shell settings put system font_scale 1.4; sleep 2
adb shell am force-stop $PKG
adb shell am start -W -n $PKG/.MainActivity --ez smokeTest true
sleep 5
crashed "large text" && FAIL=1
shot LargeHome
adb shell input swipe $X $Y1 $X $Y2 400; sleep 1
shot LargeHomeLower
for i in 1 2; do adb shell input swipe $X $Y1 $X $Y2 400; done; sleep 1
shot LargeHomeBottom
adb shell settings put system font_scale 1.0

# Google Home: open its section and tap Connect (no Google account here, so this checks it doesn't crash)
adb shell am force-stop $PKG
adb shell am start -W -n $PKG/.MainActivity --ez smokeTest true --es open settings
sleep 4
tapText "Google Home" && sleep 2 && {
  shot GHomeSection
  adb shell input swipe 160 520 160 220 400; sleep 1
  tapText "Connect Google Home"; sleep 8
  crashed "Google Home connect" && FAIL=1
  shot GHomeConnect
  adb shell input keyevent KEYCODE_BACK; sleep 3
  shot GHomeAfter; }

# Google Home with two example devices: the Home card, the trimmed section and a device's rules panel
adb shell am force-stop $PKG
adb shell am start -W -n $PKG/.MainActivity --ez smokeTest true --ez exampleHome true
sleep 4
adb shell input swipe 160 520 160 200 400; sleep 1; shot GHomeCard
# Tap the geyser: its details (today, the last 7 days), then its timers and a new timer
tapText "Geyser" && sleep 2 && {
  crashed "device details" && FAIL=1
  shot DeviceDetails
  adb shell input swipe 160 560 160 160 400; sleep 1; shot DeviceDetailsLower
  tapText "id/ddWeek" && sleep 1 && shot DeviceWeekTip
  tapText "Timers" && sleep 2 && {
    crashed "timers" && FAIL=1
    shot Timers
    tapText "Add timer" && sleep 2 && { crashed "new timer" && FAIL=1; shot TimerNew; adb shell input keyevent KEYCODE_BACK; sleep 1; }
    adb shell input keyevent KEYCODE_BACK; sleep 1; }
}
adb shell am force-stop $PKG
adb shell am start -W -n $PKG/.MainActivity --ez smokeTest true --ez exampleHome true --es open settings
sleep 4
tapText "Google Home" && sleep 2 && {
  adb shell input swipe 160 520 160 260 400; sleep 1; shot GHomeTrimmed
  tapText "Geyser" && sleep 2 && { adb shell input swipe 160 560 160 160 400; sleep 1; } && tapText "Rules" && sleep 2 && {
    crashed "device rules panel" && FAIL=1
    shot DeviceRules
    adb shell input swipe 160 560 160 160 400; sleep 1; shot DeviceRulesLower
    adb shell input keyevent KEYCODE_BACK; sleep 1; }
}

# 11. Spring motion: the rest of the test runs with animations off, so switch them on and record a short clip
pos() {
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null
  adb pull /sdcard/ui.xml ui.xml >/dev/null
  python3 - "$1" <<'PY'
import re, sys
want = sys.argv[1]
xml = open("ui.xml", encoding="utf-8").read()
for m in re.finditer(r'<node [^>]*>', xml):
    n = m.group(0)
    if f'text="{want}"' in n or f'content-desc="{want}"' in n or (want.startswith("id/") and f':{want}"' in n):
        x1, y1, x2, y2 = map(int, re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', n).groups())
        print((x1 + x2) // 2, (y1 + y2) // 2); break
PY
}
for k in window_animation_scale transition_animation_scale animator_duration_scale; do adb shell settings put global $k 1; done
adb shell am force-stop $PKG
adb shell am start -W -n $PKG/.MainActivity --ez smokeTest true
sleep 5
P_HISTORY=$(pos History); P_WIDGETS=$(pos Widgets); P_SETTINGS=$(pos Settings); P_RING=$(pos id/homeBattBar)
adb shell input tap $P_SETTINGS; sleep 2
P_BATTERY=$(pos Battery); P_FORECAST=$(pos "Solar forecast"); P_HOME=$(pos Home)
adb shell input tap $P_HOME; sleep 2
echo "positions: $P_HISTORY | $P_WIDGETS | $P_SETTINGS | $P_RING | $P_BATTERY | $P_FORECAST | $P_HOME"
adb shell am force-stop $PKG
adb shell screenrecord --size 540x1200 --bit-rate 1000000 --time-limit 26 /sdcard/springs.mp4 &
REC=$!
sleep 1
adb shell am start -n $PKG/.MainActivity --ez smokeTest true; sleep 5      # the battery ring springs up from empty
adb shell input tap $P_HISTORY; sleep 1.3
adb shell input tap $P_WIDGETS; sleep 1.3
adb shell input tap $P_SETTINGS; sleep 1.5
adb shell input tap $P_BATTERY; sleep 1.5
adb shell input tap $P_BATTERY; sleep 1.2
adb shell input tap $P_FORECAST; sleep 1.5
adb shell input tap $P_HOME; sleep 1
adb shell input swipe $X $Y1 $X $Y2 400; sleep 0.5
P_CELL=$(pos id/fcellValue); echo "cell: $P_CELL"
adb shell input tap $P_CELL; sleep 2.5                                    # a tile squashes, then its panel springs up
adb shell input keyevent KEYCODE_BACK
wait $REC
sleep 1
crashed "spring motion" && FAIL=1
adb pull /sdcard/springs.mp4 springs.mp4 >/dev/null && {
  echo "VIDEO_springs_START"; base64 -w 20000 springs.mp4; echo; echo "VIDEO_springs_END"; }
for k in window_animation_scale transition_animation_scale animator_duration_scale; do adb shell settings put global $k 0; done

echo "---- preview warnings ----"
adb logcat -d -s WidgetPreview:W | head -60
exit $FAIL
