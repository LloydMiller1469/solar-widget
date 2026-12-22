# Google Home APIs SDK

Google Home control (switching a geyser, pool pump or plugs with spare solar) uses Google's Home APIs.
Google doesn't publish that SDK on a public Maven server: you download it after signing in at
https://developers.home.google.com/apis/android/sdk.

The build looks for it here, laid out as a Maven repository (for example
`home-sdk/com/google/android/gms/play-services-home/17.1.0/...`). When it isn't here, the app builds
without Google Home control, using `app/src/nohome/java/.../GoogleHome.kt` in place of the real one.
