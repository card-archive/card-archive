# Card Archive

A small, private Android app for keeping your own payment card details.

- **Tap to add:** hold a contactless card to the back of the phone and the number and expiry are read from the chip. The CVV isn't on the chip, so you type it in, along with the name if the card doesn't share it.
- **Encrypted:** cards are stored in one AES-256-GCM file. The key lives in the Android Keystore and only works for 2 minutes after you unlock with fingerprint, face or your screen lock.
- **Offline:** the app has no internet permission, is excluded from backups, and hides its screen from screenshots and the recent-apps view.
- **Copy fields:** tap Copy next to any field. Android 13+ hides the copied value in the clipboard preview.

## Install

1. Open the [latest release](../../releases/latest) on your phone.
2. Download `CardArchive-N.apk` and open it. Allow "Install unknown apps" for your browser or Files app if asked.
3. Later builds install over the old one and keep your cards, because every build is signed with the same key.

## Build

GitHub Actions builds every push to `main` (see `.github/workflows/build.yml`) and publishes a signed APK as a release.
The signing key is `signing/release.p12`, encrypted with AES-256. Its password is stored only in the repository secret `SIGNING_PASSWORD`.

## Good to know

- If you remove your phone's screen lock, Android deletes the key and the saved cards can't be opened any more.
- Uninstalling the app deletes the cards. Keep a copy in your password manager too.
- Bank suggestions come from [binlist-data](https://github.com/iannuttall/binlist-data) by Ian Nuttall, licensed [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/), reduced to the columns the app needs (`app/src/main/assets/bins.tsv.gz`). They're only suggestions and may be out of date.
- Chip reading uses [EMV-NFC-Paycard-Enrollment](https://github.com/devnied/EMV-NFC-Paycard-Enrollment) (Apache 2.0).
