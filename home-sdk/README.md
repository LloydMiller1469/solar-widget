# Google Home APIs SDK

Google Home control (switching a geyser, pool pump or plugs with spare solar) uses Google's Home APIs.
Google doesn't publish that SDK on a public Maven server: you download it after signing in at
https://developers.home.google.com/apis/android/sdk, and its licence doesn't allow sharing it.

So it's kept here encrypted, and only this repository's builds can unlock it:

- `sdk.tar.gz.enc`: the SDK's Maven files (no docs), encrypted with a random key.
- `sdk.key.enc`: that random key, encrypted with `key.pub`.
- `key.pub` / `key.pem.enc`: a key pair made once by `.github/workflows/home-sdk-key.yml`. The private
  half is locked with the `SIGNING_PASSPHRASE` secret, so it never exists unencrypted outside a build.

During a build, `.github/workflows/build.yml` unlocks it into `home-sdk/com/...` (ignored by git).
When it isn't there, the app builds without Google Home control, using
`app/src/nohome/java/.../GoogleHome.kt` in place of the real one.

To update the SDK: unzip the new download without the `*-javadoc.jar` files, `tar czf` its `com`
folder, encrypt it with a new random key (`openssl enc -aes-256-cbc -pbkdf2 -iter 100000`), encrypt
that key with `openssl pkeyutl -encrypt -pubin -inkey key.pub -pkeyopt rsa_padding_mode:oaep`, and
change the version in `app/build.gradle.kts`.
