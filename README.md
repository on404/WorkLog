# Work Log

A simple, clean Android app for logging when you start and stop work, with a monthly PDF report.

## Features
- **One big button**: green **CHECK IN** when you're not at work, red **CHECK OUT** while you are (with a live timer)
- **Several check-ins / check-outs per day** (e.g. a lunch break), grouped by day with each session, the break time and a day total
- **Long-press** the button to check in or out at a time you choose
- **+ Add** for any day: check-in and check-out, **check-in only**, or **check-out only**
  (a lone check-in and a lone check-out from the same shift are joined automatically)
- Tap any entry to add or change its times, or delete it
- **PDF monthly report**: one line per session (date, check-in, check-out, hours), a day total for split days,
  then the **number of work days** and **total hours**. Saved to **Downloads**; open or share it from the app.
- At the start of a new month, a banner offers last month's report
- **Dark mode** that follows the phone's setting
- Works offline and has **no internet permission**: your data stays on the phone

## Install
Download `WorkLog.apk` from the repository's **Releases** page and open it on your phone
(Android 8.0 or newer). Allow installing from that source when Android asks.

## Rules the app follows
- A shift that ends after midnight counts toward the day it started (shown as "+1").
- A check-in older than 24 hours without a check-out is shown as "missing check-out", not as "at work".
- Entries with only one time are marked in the list and the PDF, and are not counted in the totals
  until both times are set.
- Work days = days with at least one complete entry; several sessions on one day count as one work day.

## Project layout
| Path | What it is |
|---|---|
| `app/src/main/java/.../MainActivity.kt` | The screen: button, list, add/edit, export |
| `app/src/main/java/.../WorkStore.kt` | Data model, storage (JSON in SharedPreferences), monthly totals |
| `app/src/main/java/.../PdfReportGenerator.kt` | Draws the A4 PDF report |
| `app/src/main/java/.../ReportExporter.kt` | Saves the PDF to Downloads |
| `app/src/test/` | Unit tests (run on the computer) |
| `app/src/androidTest/` | Device tests (run on an emulator): storage, PDF, export, UI |
| `.github/workflows/ci.yml` | CI: build, unit tests, lint, device tests on Android 11 and 16 |

## Build and test
Open the folder in Android Studio and press **Run**, or from a terminal:

```
./gradlew assembleDebug               # debug APK
./gradlew testDebugUnitTest           # unit tests
./gradlew connectedDebugAndroidTest   # device tests (emulator or phone connected)
./gradlew lintDebug                   # lint
```

Toolchain: Android Gradle Plugin 8.13, Gradle 8.14, Kotlin 2.2, JDK 17, compileSdk/targetSdk 36, minSdk 26.

### CI
Every push to `main` runs `.github/workflows/ci.yml`. It builds an **unsigned** release APK, runs the
unit tests, lint, and the device tests on Android 11 and Android 16 emulators (with light/dark
screenshots), and publishes all results to the `ci-output` branch.

## Signing and releases
The release APK must always be signed with the **same key**, or Android will refuse to install
updates. The key (`worklog-signing-key.jks` + its password) is **not stored in this repository** on
purpose: anyone who could read it could sign a fake update.

To sign locally, put the key in a git-ignored `keystore/` folder:

```
keystore/release.jks
keystore/keystore.properties   # storePassword, keyPassword, keyAlias=worklog, storeFile=../keystore/release.jks
```

Then `./gradlew assembleRelease` produces a signed `app-release.apk`.

Releases are published by pushing a version tag (e.g. `v1.3`) on a separate commit that holds the
signed `WorkLog.apk`, `RELEASE_NOTES.md` and the release workflow (see tag `v1.2` for the template).
The workflow installs the APK on an Android 16 emulator, checks it opens, updates cleanly and is not
debuggable, and then creates the GitHub Release. Using tags instead of a branch keeps `main` free of
APK files and avoids GitHub's "Compare & pull request" prompt.

## Security notes
- No internet permission; data leaves the phone only when you share a PDF.
- Release builds are not debuggable.
- The app shares files only from its own reports folder.
- If saved data is ever unreadable, a copy is kept instead of being overwritten.
- Phone backup is on (`allowBackup`), so your log moves with you to a new phone.
