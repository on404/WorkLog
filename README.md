# Work Log

A simple, clean Android app for logging when you start and stop work, with a monthly PDF report.

## Features
The app is four full-screen pages you swipe **left and right** (no scrolling down):
**① Check in/out** (main page, with a softly moving blob around the button) · **② This week** ·
**③ Month** (monthly goal + PDF report) · **④ Entries**. The dots at the bottom show where you are;
tap a dot to jump there, and Back returns to the main page.
The week page shows a bar per day with the daily-goal line; the month page shows a heat-map calendar
(each day coloured by hours worked, green when the daily goal was reached).

- **One big button**: green **CHECK IN** when you're not at work, red **CHECK OUT** while you are (with a live timer)
- **Several check-ins / check-outs per day** (e.g. a lunch break), grouped by day with each session, the break time and a day total
- **Long-press** the button to check in or out at a time you choose
- **+ Add** for any day: check-in and check-out, **check-in only**, or **check-out only**
  (a lone check-in and a lone check-out from the same shift are joined automatically)
- Tap any entry to add or change its times, or delete it
- **PDF monthly report**: one line per session (date, check-in, check-out, hours), a day total for split days,
  then the **number of work days** and **total hours**. Saved to **Downloads**; open or share it from the app.
  Goals and forecasts are **never** printed in the PDF; CI checks every report the app produces for this.
- At the start of a new month, a banner offers last month's report
- **Dark mode** that follows the phone's setting
- **Weekly goal** (default **42 hours**, 5 or 6 work days, week starting Sunday or Monday; tap ⚙ on the
  "This week" card to change it):
  - **Today's goal** = hours still needed this week ÷ work days left (including today); it stays fixed all day
  - **Left today**: how much more to work today
  - **If you stop now**: what's left this week, spread over the remaining work days
  - A **notification** the moment you pass today's goal (once a day, only while checked in)
- **Monthly goal** in the month card: work days in the month × one day's share (the sum of that month's
  weekly goals), with progress and "if you stop now" per remaining work day. For past months it shows
  whether the goal was met.
- Works offline and has **no internet permission**: your data stays on the phone

## Home-screen widgets
Long-press the home screen → **Widgets** → **Work Log**:

| Widget | Size | Shows |
|---|---|---|
| **Check in / out** | 2×2 | Status, live timer, today's progress, and a **CHECK IN / CHECK OUT** button |
| **This week** | 4×2 | Weekly goal and progress, today's goal / left, bars per day |
| **Month** | 4×3 | Monthly goal %, work days and hours, heat-map calendar |
| **Today's entries** | 4×2 | Today's check-ins and check-outs with the day total |

Every widget can be resized from its smallest to full-screen size and changes its layout to fit:
the check-in widget becomes just a button at its smallest, a one-row strip when short, and a big
centred timer when large; the week and month widgets only show their charts where they are readable;
today's entries shows as many lines as fit, then "+ N more".

Tapping a widget opens the app on that page. Widgets refresh whenever your data changes (and every 30 minutes);
the check-in timer ticks live.

## Install
Download `WorkLog.apk` from the repository's **Releases** page and open it on your phone
(Android 8.0 or newer). Allow installing from that source when Android asks.

## Rules the app follows
- A shift that ends after midnight counts toward the day it started (shown as "+1").
- A check-in older than 24 hours without a check-out is shown as "missing check-out", not as "at work".
- Entries with only one time are marked in the list and the PDF, and are not counted in the totals
  until both times are set.
- Work days = days with at least one complete entry; several sessions on one day count as one work day.
- Weekly goal: work days are the first 5 or 6 days from the week start (Sunday → Sun–Thu / Sun–Fri,
  Monday → Mon–Fri / Mon–Sat). Hours worked on a day off still count toward the week.
  The default week start is Sunday on Israeli phones and Monday elsewhere.
- The weekly count **restarts every month**. A week that crosses into a new month is cut at the 1st:
  each part gets the weekly goal minus one day's share for every work day in the other month.
  Example (42h, Sun–Thu): a month that starts on Monday gives that first week 42h − 8h24m = 33h36m
  for Mon–Thu; hours from the previous month don't count.

## Project layout
| Path | What it is |
|---|---|
| `app/src/main/java/.../MainActivity.kt` | The screen: button, list, add/edit, export |
| `app/src/main/java/.../WorkStore.kt` | Data model, storage (JSON in SharedPreferences), monthly totals |
| `app/src/main/java/.../PdfReportGenerator.kt` | Draws the A4 PDF report |
| `app/src/main/java/.../ReportExporter.kt` | Saves the PDF to Downloads |
| `app/src/main/java/.../WeeklyGoal.kt` | Weekly goal settings and the today / week calculation |
| `app/src/main/java/.../GoalNotifications.kt` | Goal alarm, notification, reboot/update rescheduling |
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

A release is a separate commit (not on `main`) that holds the signed `WorkLog.apk`, `RELEASE_NOTES.md`
and the release workflow (tag `v1.3` is the template). Push it as a version tag (`v1.4`) or to a branch
named `release`. The workflow installs the APK on an Android 16 emulator, checks it opens, updates
cleanly and is not debuggable, then creates the GitHub Release and its tag. If it came from the
`release` branch, it deletes that branch afterwards, so `main` stays free of APK files.

## Credits
Font: [Manrope](https://github.com/sharanda/manrope), SIL Open Font License 1.1 (see `FONT_LICENSE_Manrope.txt`).

## Security notes
- No internet permission; data leaves the phone only when you share a PDF.
- Permissions: notifications (asked once, for the daily goal) and "run at startup" (to re-set the goal alarm after a restart).
- Release builds are not debuggable.
- The app shares files only from its own reports folder.
- If saved data is ever unreadable, a copy is kept instead of being overwritten.
- Phone backup is on (`allowBackup`), so your log moves with you to a new phone.
