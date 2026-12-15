# Solar Widget for Sunsynk

An Android app and set of home-screen widgets for Sunsynk solar systems. It shows your
battery, solar, home and grid power at a glance, with history charts and alerts.

> **Unofficial.** This app is not made by, endorsed by or affiliated with Sunsynk.
> It reads the same cloud data as the Sunsynk Connect and Sunsynk Saver apps, using
> your own Sunsynk account. If Sunsynk changes how its cloud works, the app may stop
> working until it's updated.

## Download

**[Download the latest APK](https://github.com/LloydMiller1469/solar-widget/releases/latest/download/SolarWidget.apk)**

1. Open the link on your Android phone (Android 8 or newer) and download the file.
2. Open it. Android will ask you to allow installs from your browser or Files app: allow it.
   You may also see a Play Protect warning about an unknown developer; that's normal
   for apps installed outside the Play Store.
3. Open **Solar Widget** and sign in with the email and password you use in Sunsynk Connect or Sunsynk Saver.

The app tells you on its Home screen when a newer version is available.

## What it does

**App**
- Home: a plain-language status ("Running on solar and charging the battery"), battery level
  with a time estimate ("Full by about 15:35"), a live animated power flow, and today's totals.
- History: 5-minute power curves for any day, battery level, and daily, monthly and yearly energy bars.
- Systems: switch between the systems on your Sunsynk account.
- Alerts (each optional): battery low, grid power off, grid power back, inverter not reporting,
  and a daily summary after sunset.
- Material You colours that follow your wallpaper.

**Widgets** (add from the app's Widgets tab, or long-press your home screen → Widgets)
- Classic and Battery ring (4 × 2), Energy flow (4 × 3), Big battery (2 × 2), Strip (2 × 1), Battery dot (1 × 1).
- Colours: Dynamic (from your wallpaper), Match phone, Light or Dark.
- Refresh every 15, 30 or 60 minutes, or tap ↻.

## Privacy

- Your Sunsynk password is stored on your phone, encrypted with a key held in Android's Keystore.
- The app talks only to Sunsynk's servers (for your data) and to GitHub (to check for updates).
  There are no ads, analytics or other servers.

## Building it yourself

The GitHub Actions workflow builds the APK, opens it on an Android emulator to check it
doesn't crash, and publishes it as the latest release.

Release builds are signed with a key that's stored encrypted in `app/release.jks.enc`.
The workflow unlocks it with the `SIGNING_PASSPHRASE` repository secret. Forks don't have
that secret, so they need their own key: replace `app/release.jks.enc` with your own
keystore encrypted the same way (`openssl enc -aes-256-cbc -pbkdf2 -iter 600000`),
using the alias `solarwidget` and your passphrase as both the store and key password.
Local builds without a key are signed with the debug key.
