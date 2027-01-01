# Solar Glance for Sunsynk, Deye, Victron and Growatt

*Previously called Solar Widget.*

Your solar system on your Android home screen. Sign in with your Sunsynk Connect, Sunsynk Saver,
Deye Cloud, Victron VRM or Growatt account, and Solar Glance shows what your system is doing at a glance,
without opening the official app: battery, solar, home and grid power, time estimates, history charts,
an optional solar forecast, alerts and a Wear OS watch app.

> **Unofficial.** This app is not made by, endorsed by or affiliated with Sunsynk, Deye, Victron
> or Growatt. It reads the same cloud data as their own apps, using your own account. If one of
> them changes how its cloud works, the app may stop working for that system until it's updated.

## Download

**[Download the latest APK](https://github.com/LloydMiller1469/solar-widget/releases/latest/download/SolarWidget.apk)**

1. Open the link on your Android phone (Android 8 or newer) and download the file.
2. Open it. Android will ask you to allow installs from your browser or Files app: allow it.
   You may also see a Play Protect warning about an unknown developer; that's normal
   for apps installed outside the Play Store.
3. Open **Solar Glance**, choose your system (Sunsynk, E-Linter, Deye Cloud, Victron VRM or Growatt)
   and sign in with the account you use in its app.

Already have Solar Widget? Installing this updates it in place; your settings and widgets stay.

![The sign-in screen: choose Sunsynk, E-Linter, Deye Cloud, Victron VRM or Growatt](docs/sign-in.png)

### Deye Cloud users

Deye only lets other apps in through its developer site, so you also need a free **App ID** and
**App Secret**:

1. Go to [developer.deyecloud.com](https://developer.deyecloud.com/app) and sign in with your Deye Cloud account.
2. Create an application (any name, e.g. Solar Glance).
3. On the Solar Glance sign-in screen, choose **Deye Cloud**, pick your region, and paste the App ID and App Secret.

Deye Cloud gives less detail than Sunsynk: grid on/off alerts, battery size and per-string solar
readings aren't available, and the day chart depends on what Deye Cloud provides for your system.

### Victron users

Victron systems with a GX device (Cerbo GX, Venus GX, Ekrano and so on) that report to the
[VRM portal](https://vrm.victronenergy.com). Instead of your VRM password, Solar Glance uses an
**access token**, which you can remove at any time:

1. Sign in to VRM and go to **Preferences → Integrations → Access tokens**.
2. Add a token (any name, e.g. Solar Glance) and copy it.
3. On the sign-in screen, choose **Victron VRM** and paste the token.

You get battery, solar (DC- and AC-coupled), home, grid, grid on/off alerts, and History from VRM's
15-minute records. Readings are as fresh as your GX's VRM logging interval (set on the GX under
VRM online portal → Log interval). Battery size isn't reported, so enter yours in Settings → Battery.

### Growatt users

Sign in with your **Growatt username and password** (the ones for the ShinePhone app or
server.growatt.com). Battery inverters show the most: SPF off-grid/storage, SPH hybrids and
MIN/MOD/MID inverters with a battery. Grid on/off alerts and battery size aren't available, and
History shows solar for months and years (no all-time view).

### After signing in

A **Finish setting up** card on Home lists what's left to do (battery size, the level your battery stops at,
the solar forecast, a widget and alerts), each with a button that takes you there. In **Settings → Battery**,
check two things so the time estimates are right (tap **What should I enter?** if you're unsure):

- **Total capacity (all batteries):** for example 2 × 5.1 kWh batteries = **10.2**. Sunsynk usually
  fills this in for you; Deye users need to enter it.
- **Battery stops at:** the shutdown or low-battery level set on your inverter, for example 25%.
  "Time left" then counts down to that level instead of 0%.

The app tells you on its Home screen when a newer version is available, or check in **Settings → About and updates**.

**Changing phones?** Your settings (battery size, alerts, forecast set-up, widget colours, Home layout and so on)
are saved with your phone's Google backup and come back on the new phone; you just sign in again. You can
also save them to a file and restore it in **Settings → About and updates**. Passwords and keys are never
included in either.

## What it does

![The app: Home, History, Widgets, Settings and alerts](docs/app-screens.png)

![Tap solar, battery, grid or home for details](docs/details.png)

**Home screen widgets**
- **Sky:** the sun's path over a small sky with your battery level, what it's doing, and the forecast by day or the cut-off time by night (4 × 2, resizes down to 2 × 2)
- **Resizable:** one widget that changes as you resize it: strip (2 × 1), big battery (2 × 2), battery ring (4 × 2) and energy flow (4 × 3)
- Six fixed styles too: Classic and Battery ring (4 × 2), Energy flow (4 × 3), Big battery (2 × 2), Strip (2 × 1) and Battery dot (1 × 1)
- **Each widget has its own settings** when you add it (and later from "Widget settings" on Android 12+): which system it shows if your account has more than one, its colours, and what tapping it does (open the app, refresh, or go straight to battery details, History or the solar forecast)
- Battery level, solar, home use and grid power, plus today's solar total
- A time estimate on every widget except the dot, like "Full by 15:35" or "7 h left"
- The battery turns amber below 30% and red below your low-battery level; the dot shows a bolt while charging
- If no new readings arrive for 30 minutes, the widget greys out and says when the last one was, so old numbers never look current
- Colours that match your wallpaper (Android 12+), follow your phone's light or dark mode, or stay always light or always dark. With wallpaper colours, solar, home and grid keep their own colours so they're easy to tell apart
- Update every 15, 30 or 60 minutes, or tap ↻ to refresh straight away

**Quick Settings and shortcuts**
- A **Quick Settings tile** shows your battery and what's happening ("Solar 62% · On battery"). Tap it to refresh, or touch and hold to open the app
- **Touch and hold the app icon** for Refresh now, History, Battery details and Solar forecast

![All six widgets in each colour option](docs/widgets.png)

**The app**
- **Works with Sunsynk, Deye, Victron and Growatt:** sign in with your Sunsynk Connect or Sunsynk Saver account (including older E-Linter setups), Deye Cloud, Victron VRM (with an access token) or Growatt.
- **Home:** a plain-English summary like "Running on solar and charging the battery", your battery level,
  a live diagram of power moving between solar, battery, home and grid, today's totals (including how much
  of your power came from the sun) and a chart of today's solar and home use so far. Tap **Customise Home**
  at the bottom to drag the cards into the order you like, hide the ones you don't need, or swap the Live
  diagram for a compact one-row version.
- **The sky behind Home:** the sun's path from sunrise to sunset across the top, with the part of the day already
  gone filled in gold, the sun (or the moon at night) where it is now, and the sky, cloud, rain or storms for your
  location. By day the ends show when your panels really start and stop, with today's expected kWh; by night a
  battery mark shows when it reaches your cut-off. Storms forecast for later today get a warning. Tap the sky for
  the forecast. The cards slide over it as you scroll. Choose Sky or Plain under Settings › Appearance.
- **Battery time estimate:** "Full by 15:35" while charging, or "8 h left · down to 25%" while discharging
  (with more detail in the battery panel). With the solar forecast on, the charging estimate follows the forecast and your usual
  home use for the rest of the day, and tells you if the battery won't be full today
  ("Up to 84% today · with forecast").
- **History:** 5-minute charts of any day's solar, home, battery and grid power, plus battery level through the day. Swipe left or right for other days. Turn on **vs yesterday** to see yesterday's solar as a faint dashed line, with totals like "▲ 16% on yesterday". Monthly, yearly and all-time energy totals are shown as bar charts. Touch any chart to see exact values, and tap Solar, Home, Battery or Grid to show or hide that line (the app remembers your choice). Today's battery chart continues as a dashed line showing where the battery is heading: down to your "Battery stops at" level at current use, or up to full while charging.
- **Details:** tap solar, battery, grid or home in the Live diagram for a panel with more:
  - Solar: each panel string's voltage, current and power, what it made today and in total, and today's peak
  - Battery: time estimate (and whether it uses the forecast), voltage, current, temperature, size, and energy charged and discharged today
  - Grid: on or off, voltage, frequency, energy bought and sold today, and the last outage
  - Home: energy used today, today's peak, and the backup circuit compared with other circuits
  - Each panel has a chart of today that you can touch for exact values. The battery panel's chart also shows the dashed estimate for the rest of the day
- **Solar forecast** (optional): how much solar to expect today and tomorrow, with a dashed line in the Today
  chart for the rest of the day. When tomorrow looks clearly weaker or sunnier, a tip suggests when to run
  heavy appliances. Tap the card to see each day hour by hour, its best hours and peak, and for today when
  the battery should be full. It uses Forecast.Solar (no account needed) or Solcast (often more accurate;
  needs your own free account, and gives more days). Turn it on in Settings and enter your location,
  panel size, the direction your panels face and the roof angle.
- **Systems:** switch between the solar systems on your account.
- **Widgets:** a live preview of every widget style with your readings. Pick the widget colours there, and add any widget to your home screen with one tap.

![Solar forecast on Home, hour by hour, and its settings](docs/forecast.png)

![Swipe between days, outage countdown, setup checklist, Customise Home, Settings sections, help, widget settings and large text](docs/more-screens.png)

### Tablets and foldables

On a tablet, or a foldable opened up, the tabs move to a rail down the left edge and Home lays out in two
columns: battery and Live on the left, the day's chart, totals and forecast on the right. History gets
bigger charts, Settings shows its sections in a list with the open one beside it, and the battery and
forecast panels open as dialogs in the middle of the screen. Upright tablets and unfolded foldables pair the
cards up instead.

Fold the phone and the cover screen carries on with the phone layout, on the same tab. Stand a foldable
half-open on a table (hinge across the middle) and Home becomes a **table-top** view: the battery and
today's chart stand up above the hinge, the live numbers and a Refresh button lie flat below.

![Tablet, folded and unfolded foldable, and table-top mode](docs/tablets.png)

**Alerts** (each one optional)
- Battery low, at a level you choose
- Grid power off, with an estimate of how long your battery will last (down to your "Battery stops at" level)
- Grid power back
- **Outage countdown:** while the grid is off, a quiet notification stays at the top of your screen with how long the battery should last ("On battery · 4 h 20 min left") and a bar for the battery level, plus Refresh and Open buttons. It goes away when the grid comes back
- Inverter not reporting
- A daily summary after sunset

Alerts are checked each time the widgets update, so one can arrive up to one update interval after the change.

**Good to know**
- Free, with no ads and no tracking.
- Needs Android 8 or newer. Works on phones, tablets and foldables.
- Settings is split into sections (System, Battery, Solar forecast, Widgets, Alerts, Watch, About and updates) in three groups, like Android's own Settings, each with a one-line summary, so you can see how things are set up at a glance.
- **Google Home control (testing):** switch a geyser, pool pump or plugs that are in Google Home (Settings → Google Home, Android 10 and newer). Every shared device gets an on/off switch on Home; with rules on, it turns on when the battery is full enough and there's as much spare solar as the device uses (for a geyser, its element), and off when the battery or grid starts covering it, the battery drops, the grid goes off or it has run long enough. A backup can make sure it runs long enough by a set time, from the grid if solar fell short, and can be skipped for a day when tomorrow looks sunnier. Drag devices into order to choose which gets spare solar first. While rules are on, the app checks every 5 minutes in the day. While Google's Home APIs are in testing, only Google accounts added as test users in the app's Google Cloud project can connect.
- **Device details and timers:** tap a device on Home for what it did today and over the last 7 days: running time, energy, how much came from solar, and a timeline. For a geyser, the app tells heating apart from "on but already hot" by the jump and drop in your home's use when the element switches, which also measures the element's power; the icon shows off, waiting for sun, heating or hot. Figures are marked "estimated from your inverter", or "measured by the device" when it reports its own power to Google Home. Timers switch a device on and off at set times and days; they're saved as Google Home automations, so they run on time even when the phone is off (your home needs an address in the Google Home app for its time zone). A timer can skip outages, which the app does by pausing it while the grid is off.
- Things move with a little spring: sections open and close, the tab bar, the battery ring after a refresh, tiles and buttons when pressed, and pop-up panels. All of it switches off with Android's "Remove animations" setting.
- The app can match your phone or stay light or dark (Settings → Appearance); widgets have their own colour setting.
- Works in dark mode and with large text: with the text size turned up, the totals go two to a row and the Live diagram becomes a simple list. Screen readers describe each chart (its high point and latest value).

Screens and widgets above use example readings.

## Wear OS watch app (optional)

![Battery and forecast tiles, and complications on a watch face](docs/watch.png)

For Wear OS 3 and newer watches, such as Galaxy Watch 4 or later and Pixel Watch.
Garmin, Huawei and other watches that don't run Wear OS can't use it.

- **Battery tile:** battery level with a ring around the edge, the time estimate, and solar, home and grid power.
  When the grid is off it shows since when and how long the battery should last.
- **Solar forecast tile:** tomorrow's expected solar compared with today (needs the solar forecast turned on in the phone app).
- **Complications** for watch faces that support them: battery level, solar power now, and the battery time estimate.
- **Watch screen** with the same readings, plus **Refresh** and **Open on phone** buttons.

The watch gets its readings from Solar Glance on your phone, so there's nothing to sign in to on the watch.
It updates whenever the phone refreshes, and looking at a tile asks the phone for a fresh reading.

### Installing it on your watch

Because Solar Glance isn't in the Play Store, the watch app has to be installed from your phone over Wi-Fi.
This takes about 5 minutes, once.

1. **Update the phone app** to the latest version (build 34 or newer) and make sure you're signed in.
2. **Turn on developer options on the watch:** Settings → System (or About watch) → About → Versions or
   Software information, then tap **Build number** (Samsung: **Software version**) 7 times.
3. **Turn on Wi-Fi debugging on the watch:** Settings → Developer options → turn on **ADB debugging**,
   then **Wireless debugging** (or **Debug over Wi-Fi**). The watch and phone must be on the same Wi-Fi network.
4. **Download [SolarWidget-Wear.apk](https://github.com/LloydMiller1469/solar-widget/releases/latest/download/SolarWidget-Wear.apk)** on your phone.
5. **Install it from your phone** with an app that installs APKs on a watch, for example **Wear Installer 2**
   or **Bugjaeger** from the Play Store. In the watch's Wireless debugging screen tap **Pair new device**,
   enter the pairing code and port in the installer app, then choose SolarWidget-Wear.apk and install.
   With a computer instead: `adb pair <ip>:<pairing port>`, `adb connect <ip>:<port>`, `adb install SolarWidget-Wear.apk`.
6. **Turn Wireless debugging off again** on the watch (it uses battery).
7. **Add the tiles:** on the watch, swipe left from the watch face, long-press a tile, tap **+**,
   and choose **Solar battery** or **Solar forecast**. For complications, long-press the watch face →
   **Customise** → pick a complication spot → **Solar Glance**.

Updates to the watch app are installed the same way. The phone and watch apps work best when they're
the same build.

## Privacy

- Your password or VRM access token (and Deye App Secret or Solcast key) is stored on your phone, encrypted with a key held in Android's Keystore.
- The app talks only to the monitoring service you sign in to (Sunsynk, Deye, Victron or Growatt) for your data, and to GitHub (to check for updates).
  If you turn on the solar forecast, it also sends your rough location (rounded to about 1 km) and panel
  details to Forecast.Solar or Solcast. Nothing from your monitoring account is shared with them.
  With the sky on Home, that same rounded location goes to Open-Meteo for the cloud and rain (no account or key).
  There are no ads, analytics or other servers.
- Location permission is only asked for if you tap "Use my location" when setting up the forecast.
- Settings backup (Google backup, or a file you save) contains only settings: never your password, token,
  Deye App Secret or Solcast key, and no readings.
- The watch app gets its readings from your phone over Wear OS's own phone-watch connection. It doesn't
  connect to Sunsynk, Deye or anything else itself.

## Building it yourself

The GitHub Actions workflow builds the phone APK and the watch APK (the `wear` module), opens them on
Android and Wear OS emulators to check they don't crash, and publishes both as the latest release.
The phone and watch apps share the application ID and signing key; Wear OS only lets them talk to
each other when both match.

Release builds are signed with a key that's stored encrypted in `app/release.jks.enc`.
The workflow unlocks it with the `SIGNING_PASSPHRASE` repository secret. Forks don't have
that secret, so they need their own key: replace `app/release.jks.enc` with your own
keystore encrypted the same way (`openssl enc -aes-256-cbc -pbkdf2 -iter 600000`),
using the alias `solarwidget` and your passphrase as both the store and key password.
Local builds without a key are signed with the debug key.
