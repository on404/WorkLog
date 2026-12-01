# Work Log – simple check in / check out app

A clean Android app (Kotlin) with **one big button**:
- **Green "CHECK IN"** when you're not at work
- **Red "CHECK OUT"** while you're checked in (with a live "Working for 03:12:45" timer)

## Features
- One-tap check in / check out, saved on the phone (works offline)
- Live clock, today's total and a list of this month's entries
- Browse past months with the ‹ › arrows
- **Long-press** the big button to check in / out at a time you choose
- **+ Add** for any day: check-in and check-out, **check-in only**, or **check-out only**
  (a lone check-in and check-out on the same shift are joined automatically)
- Tap any entry to add or change its check-in/out time, or delete it
- **Several check-ins / check-outs per day** (e.g. lunch break): grouped by day with each session, the break time and a day total
- **Dark mode** that follows your phone's setting
- **PDF monthly report**: each day on its own line (date, check-in, check-out, hours),
  then the **number of work days** and **total hours** at the end
- When a new month starts, a banner offers last month's report for download
- PDF is saved to **Downloads** (`work_report_2026-11.pdf`) and can be opened or shared

## How to run
1. Install [Android Studio](https://developer.android.com/studio) (any recent version).
2. Unzip, then **File → Open** and choose the `WorkLog` folder.
3. Wait for Gradle sync to finish, plug in your phone (USB debugging on) or start an emulator.
4. Press ▶ **Run**.

To get an installable APK: **Build → Build App Bundle(s) / APK(s) → Build APK(s)**.

**No PC?** Push this folder to a GitHub repository. The included workflow
(`.github/workflows/build.yml`) builds the APK automatically. Download it from the
**Actions** tab → latest run → *WorkLog-debug-apk*.

## Notes
- Requires Android 8.0 (API 26) or newer.
- A shift that ends after midnight counts toward the day it started (shown as "+1").
- Entries with only one time are marked in the list and the PDF but not counted in the totals until both times are set.
- Work days = days with at least one completed check in/out. Several sessions in one day each get their own line in the PDF, followed by a day total, and count as one work day.

## Code map
| File | What it does |
|---|---|
| `MainActivity.kt` | Screen, button logic, editing, export dialog |
| `WorkStore.kt` | Saves sessions (JSON in SharedPreferences) + monthly totals |
| `PdfReportGenerator.kt` | Draws the A4 PDF report |
| `ReportExporter.kt` | Saves the PDF to Downloads |
