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

### New in 3.9
- **Android Auto**: a screen for the car with an "At work" switch, a "Break" switch, today's goal and the week.
  Google shows it only when the app was installed from Google Play (a private test track is enough), not with the APK
  from GitHub: see [`play/android-auto.md`](play/android-auto.md).

### New in 3.8
- **Fixed**: 3.7 crashed when the phone was turned sideways. Sideways now also shows today's goal as a ring.
- **Fixed**: Undo after deleting an entry can't replace a newer check-in any more.
- **Night shifts into the rest day**: the 150% of the rest day and holidays now goes by the clock. A Friday
  night shift gets it from midnight, and a Saturday night shift until midnight.
- **Fixed**: when the week's goal was already reached, the next work day said "0h 00m left". It now says so.
- **Backups include your workplaces**, so automatic check-in moves to a new phone (turn it on there once).
  Undo after a restore also brings back payslips, pay settings and workplaces.

### New in 3.7
- **Today's goal on the main page** as a ring with the % done, today's hours and goal, and (while you
  are at work) the time you'll reach it.

### New in 3.6
- **Today's goal widget**: a ring on the home screen with today's hours, what's left, and (while you
  are at work) the time you'll reach the goal. Green when done. A button checks in and out.

### New in 3.5
- **Evening and night pay**: set an evening and a night rate (a % of your hour, e.g. 125%, or an amount
  per hour) and their hours (16:00–22:00 and 22:00–06:00 by default). Day hours keep your regular rate.
  Pay & tax shows the evening and night hours and what they add.
- **Night shifts by law**: a shift with 2 hours or more between 22:00 and 06:00 is a full day after
  7 hours, so overtime starts from the 8th hour.
- The iPhone and Apple Watch version is in [WorkLog-IOS](https://github.com/on404/WorkLog-IOS).

### New in 3.4.1
- **Monthly salary**: choose "By the hour" or "Monthly salary" in Settings → Pay. With a salary, one hour
  is worth the salary ÷ 182 (at your job scope); overtime, rest-day and part-time extra hours are counted from it.
- **Global overtime** (שעות נוספות גלובליות): enter the fixed monthly payment and the app shows how many
  overtime hours it really buys, and how much more your hours are worth when it doesn't cover them.

### New in 3.4
- **Part-time (job scope)**: set your scope (e.g. 50%); the week's hours follow it. Each month shows the
  share of full time you actually worked, and hours above your scope ("extra hours", 100%) apart from overtime.
- **Israeli pay rules (app only)**: overtime after 8.6 h a day (7.6 on the short day) or 42 h a week —
  the first 2 hours at 125%, then 150%; the weekly rest day and holidays at 150%. All editable.
- **Vacation and sick-day balances**, and **travel days** with the daily refund.
- **Payslips and the tax refund check**: add payslips (PDF or photo; numbers are read from text PDFs on
  Android 15+, and you check them). After the year ends the app estimates the year's tax from that
  year's brackets and your credit points, compares it with the tax withheld, explains the likely reasons
  and the steps to claim with Form 135 (up to 6 years back).
- **Year view**: hours by month, totals, average day, longest day, overtime and days off.
- **Smart reminders**: "you usually start at…" and "still at work?" learned from your last 6 weeks.
- **Live Update** (Android 16+): the running time as a chip in the status bar.
- **Voice**: "Hey Google, open check in on WorkLog" (Assistant App Actions).
- **App lock** with fingerprint / face / screen lock, and **password-protected backups** (AES-256).
- **Import** hours from a CSV or Excel file.
- **Watch**: a watch-face complication with today's hours; the tile's timer now counts on the watch.
- Opens faster (start-up profile); automatic accessibility checks in the tests.

### New in 3.3
- **Automatic check-in for big sites**: a workplace can have up to 10 spots (one per building or gate),
  each with an area from 50 m to 1 km. Arriving at any spot checks you in; you're checked out only
  after leaving all of them, and coming back within 10 minutes continues the same entry.
  Add a spot where you stand, or paste coordinates from a map app.
- **Several workplaces and jobs**: up to 10 workplaces, each linked to a job. Tap the status line to
  switch job; reports can be for one job or all of them.
- **One entry sheet** to add or change an entry (day, check-in, check-out, job, note), with a warning
  when times overlap and **Undo** after deleting.
- **Take a break** button while at work; the big button then says **END BREAK**.
- **Days off**: tap a day in the month calendar to mark vacation, sick day or holiday. Israeli holidays
  can be days off automatically. The week's hours are shared by the other days.
- **Pay**: optional hourly rate (per job) shows the month's earnings and overtime — in the app only.
- **Report extras** (optional): your name, employer, a total line after each week and a signature line.
  The report still shows only days, times and hours.
- **Battery saver mode**: no animations, and widgets and location checks update less often. It also
  turns on by itself with the phone's Battery Saver.
- **Weekly automatic backup** to a folder you choose (only while charging; keeps the last 4).
- **Settings page** that saves every change at once; landscape and tablet layouts; colours from your
  wallpaper (Android 12+); a few tips on first start; a reminder about a check-in left open.
- **Android Auto**: check in and out and take a break on the car's screen (needs an install from Google Play, see
  [`play/android-auto.md`](play/android-auto.md)).
- **Wear OS tile** (`WorkLog-wear.apk`): status, today's hours and a check-in / check-out button.

## Home-screen widgets
Long-press the home screen → **Widgets** → **Work Log**:

| Widget | Size | Shows |
|---|---|---|
| **Check in / out** | 2×2 | Status, live timer, today's progress, and a **CHECK IN / CHECK OUT** button |
| **This week** | 4×2 | Weekly goal and progress, today's goal / left, bars per day |
| **Month** | 4×3 | Monthly goal %, work days and hours, heat-map calendar |
| **Today's entries** | 4×2 | Today's check-ins and check-outs with the day total |
| **Today's goal** | 2×2 | A ring with today's hours and goal, what's left and when you'll reach it, and a check-in / out button |

Every widget can be resized from its smallest to full-screen size and changes its layout to fit:
the check-in widget becomes just a button at its smallest, a one-row strip when short, and a big
centred timer when large; the week and month widgets only show their charts where they are readable;
today's entries shows as many lines as fit, then "+ N more".

Tapping a widget opens the app on that page. Widgets refresh whenever your data changes (and every 30 minutes);
the check-in timer ticks live.

## Install
Download `WorkLog.apk` from the repository's **Releases** page and open it on your phone
(Android 6.0 or newer). Allow installing from that source when Android asks.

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
| `app/src/main/java/.../MainActivity.kt` | The four pages: button, week, month, entries |
| `app/src/main/java/.../EntryEditor.kt` / `EntriesList.kt` / `ReportUi.kt` | Entry sheet, entries list, report download |
| `app/src/main/java/.../SettingsActivity.kt` / `SettingsUi.kt` | Settings page, workplaces, jobs, backup / restore |
| `app/src/main/java/.../WorkStore.kt` / `SessionCodec.kt` | Data model and compact storage (`entries.wlog`) |
| `app/src/main/java/.../WeeklyGoal.kt` / `Extras.kt` | Week and month calculation, days off, Israeli holidays, jobs, pay |
| `app/src/main/java/.../AutoCheckIn.kt` | Workplaces, spots and arriving / leaving |
| `app/src/main/java/.../PdfReportGenerator.kt` / `SheetExport.kt` | PDF, Excel and CSV reports |
| `app/src/main/java/.../AutoBackup.kt` / `WearSync.kt` | Weekly folder backup; Wear OS tile updates |
| `app/src/main/java/.../CarScreen.kt` | The Android Auto screen |
| `wear/` | The Wear OS tile app |
| `LICENSE` | The license of the app (GPL 3) |
| `licenses/fonts/` | The licenses of the fonts the app uses |
| `app/src/test/` | Unit tests (run on the computer) |
| `app/src/androidTest/` | Device tests (run on an emulator) |
| `.github/workflows/ci.yml`, `.github/smoke.sh` | CI: build, tests, lint, device tests on Android 6, 11, 16, 17, QA + security tap-through |

## Build and test
Open the folder in Android Studio and press **Run**, or from a terminal:

```
./gradlew assembleDebug               # debug APK
./gradlew testDebugUnitTest           # unit tests
./gradlew connectedDebugAndroidTest   # device tests (emulator or phone connected)
./gradlew lintDebug                   # lint
```

Toolchain: Android Gradle Plugin 9.4 (built-in Kotlin), Gradle 9.9, JDK 17, compileSdk/targetSdk 37, minSdk 23 (watch: 30).

### CI
Every push to `main` runs `.github/workflows/ci.yml`. It builds an **unsigned** release APK, runs the
unit tests, lint, the device tests on Android 6, 11, 16 (small screen) and 17 emulators, taps through
the shrunk release build with QA and security checks, takes light / dark / Hebrew / large-text
screenshots, and publishes all results to the `ci-output` branch.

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

## License
Copyright © 2026 on404. Work Log is free software under the [GNU General Public License, version 3](LICENSE): you can
use, change and share it, and if you share your own version, its source code has to be available under the same
license. It comes without any warranty.

The fonts have their own license, see below.

## Credits
Font: [Manrope](https://github.com/sharanda/manrope), SIL Open Font License 1.1 (see [`licenses/fonts`](licenses/fonts)).

## Security notes
- No internet permission; data leaves the phone only when you share a report or a backup.
- Permissions: notifications (asked once, for the daily goal), "run at startup" (to re-set the goal alarm after a restart),
  fingerprint / face (only for the app lock) and location (only for automatic check-in).
- Release builds are not debuggable.
- The app shares files only from its own reports folder.
- If saved data is ever unreadable, a copy is kept instead of being overwritten.
- Phone backup is on (`allowBackup`), so your log moves with you to a new phone.
