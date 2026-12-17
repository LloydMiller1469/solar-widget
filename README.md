# Solar Widget for Sunsynk

Your Sunsynk or Deye solar system on your Android home screen. Sign in with your Sunsynk Connect,
Sunsynk Saver or Deye Cloud account, and Solar Widget shows what your system is doing at a glance,
without opening the official app: battery, solar, home and grid power, history charts and alerts.

> **Unofficial.** This app is not made by, endorsed by or affiliated with Sunsynk or Deye.
> It reads the same cloud data as the Sunsynk Connect, Sunsynk Saver and Deye Cloud apps,
> using your own account. If Sunsynk changes how its cloud works, the app may stop
> working until it's updated.

## Download

**[Download the latest APK](https://github.com/LloydMiller1469/solar-widget/releases/latest/download/SolarWidget.apk)**

1. Open the link on your Android phone (Android 8 or newer) and download the file.
2. Open it. Android will ask you to allow installs from your browser or Files app: allow it.
   You may also see a Play Protect warning about an unknown developer; that's normal
   for apps installed outside the Play Store.
3. Open **Solar Widget** and sign in with the email and password you use in Sunsynk Connect,
   Sunsynk Saver or Deye Cloud.

### Deye Cloud users

<img src="docs/sign-in.png" alt="Signing in with Deye Cloud" width="300" align="right">

Deye only lets other apps in through its developer site, so you also need a free **App ID** and
**App Secret**:

1. Go to [developer.deyecloud.com](https://developer.deyecloud.com/app) and sign in with your Deye Cloud account.
2. Create an application (any name, e.g. Solar Widget).
3. On the Solar Widget sign-in screen, choose **Deye Cloud**, pick your region, and paste the App ID and App Secret.

Deye Cloud gives less detail than Sunsynk: grid on/off alerts, battery size and per-string solar
readings aren't available, and the day chart depends on what Deye Cloud provides for your system.

<br clear="right">

The app tells you on its Home screen when a newer version is available.

## What it does

![The app: Home, History, Widgets, Settings and alerts](docs/app-screens.png)

![Tap solar, battery, grid or home for details](docs/details.png)

**Home screen widgets**
- Six styles: Classic and Battery ring (4 × 2), Energy flow (4 × 3), Big battery (2 × 2), Strip (2 × 1) and Battery dot (1 × 1)
- Battery level, solar, home use and grid power, plus today's solar total
- A time estimate on every widget except the dot, like "Full by 15:35" or "7 h left"
- The battery turns amber below 30% and red below your low-battery level; the dot shows a bolt while charging
- If no new readings arrive for 30 minutes, the widget greys out and says when the last one was, so old numbers never look current
- Colours that match your wallpaper (Android 12+), follow your phone's light or dark mode, or stay always light or always dark. With wallpaper colours, solar, home and grid keep their own colours so they're easy to tell apart
- Update every 15, 30 or 60 minutes, or tap ↻ to refresh straight away. Tap a widget to open the app

![All six widgets in each colour option](docs/widgets.png)

**The app**
- **Works with Sunsynk and Deye:** sign in with your Sunsynk Connect or Sunsynk Saver account (including older E-Linter setups), or your Deye Cloud account.
- **Home:** a plain-English summary like "Running on solar and charging the battery". Your battery level comes with a time estimate, such as "Full by about 15:35" or "About 7 h left". In Settings, enter your total battery size (all batteries together, e.g. 2 × 5.1 = 10.2 kWh) and the level your inverter stops at, so "time left" counts down to that level instead of 0%. With the solar forecast on, the charging estimate follows the forecast for the rest of the day, and tells you if the battery won't be full today ("Not full today: about 84% by 17:00"). A live diagram shows power moving between solar, battery, home and grid, and today's totals show how much of your power came from the sun. A small chart shows today's solar and home use so far.
- **History:** 5-minute charts of any day's solar, home, battery and grid power, plus battery level through the day. Monthly, yearly and all-time energy totals are shown as bar charts. Touch any chart to see exact values, and tap Solar, Home, Battery or Grid to show or hide that line (the app remembers your choice).
- **Details:** tap solar, battery, grid or home in the Live diagram for a panel with more:
  - Solar: each panel string's voltage, current and power, what it made today and in total, and today's peak
  - Battery: time estimate, voltage, current, temperature, size, and energy charged and discharged today
  - Grid: on or off, voltage, frequency, energy bought and sold today, and the last outage
  - Home: energy used today, today's peak, and the backup circuit compared with other circuits
  - Each panel has a chart of today that you can touch for exact values
- **Solar forecast** (optional): how much solar to expect today and tomorrow, with a dashed line in the Today chart for the rest of the day. When tomorrow looks clearly weaker or sunnier, a tip suggests when to run heavy appliances. Tap the card for each day hour by hour and its best hours. It uses Forecast.Solar (no account needed) or Solcast (more accurate; needs your own free account). Turn it on in Settings and enter your location, panel size, the direction your panels face and the roof angle.
- **Systems:** switch between the solar systems on your account.
- **Widgets:** a live preview of every widget style with your readings. Pick the widget colours there, and add any widget to your home screen with one tap.

![Solar forecast on Home, hour by hour, and its settings](docs/forecast.png)

**Alerts** (each one optional)
- Battery low, at a level you choose
- Grid power off, with an estimate of how long your battery will last
- Grid power back
- Inverter not reporting
- A daily summary after sunset

Alerts are checked each time the widgets update, so one can arrive up to one update interval after the change.

**Good to know**
- Free, with no ads and no tracking.
- The app tells you on its Home screen when an update is available.
- Needs Android 8 or newer.

Screens and widgets above use example readings.

## Privacy

- Your password (and Deye App Secret or Solcast key) is stored on your phone, encrypted with a key held in Android's Keystore.
- The app talks only to Sunsynk's or Deye's servers (for your data) and to GitHub (to check for updates).
  If you turn on the solar forecast, it also sends your rough location (rounded to about 1 km) and panel
  details to Forecast.Solar or Solcast. Nothing from your Sunsynk or Deye account is shared with them.
  There are no ads, analytics or other servers.
- Location permission is only asked for if you tap "Use my location" when setting up the forecast.

## Building it yourself

The GitHub Actions workflow builds the APK, opens it on an Android emulator to check it
doesn't crash, and publishes it as the latest release.

Release builds are signed with a key that's stored encrypted in `app/release.jks.enc`.
The workflow unlocks it with the `SIGNING_PASSPHRASE` repository secret. Forks don't have
that secret, so they need their own key: replace `app/release.jks.enc` with your own
keystore encrypted the same way (`openssl enc -aes-256-cbc -pbkdf2 -iter 600000`),
using the alias `solarwidget` and your passphrase as both the store and key password.
Local builds without a key are signed with the debug key.
