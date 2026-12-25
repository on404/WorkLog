# Security and privacy — Work Log

Last full review: 2 December 2026 (version 3.2). Code scan of the storage, pay, backup, notification,
location and watch parts: 25 December 2026 (version 3.7); its fixes are in 3.8.

## What the app protects

| What | How |
| --- | --- |
| Your entries and settings | Stored only in the app's private folder; no internet permission, no account, no server |
| Workplace location (auto check-in) | Off by default; only the workplace spots are saved; never in Android's device backup or phone-to-phone transfer. Since 3.8 they are in the backup files you make yourself |
| Payslips | In the app's private folder; never in Android's device backup. Your own backup files hold the numbers, not the pictures |
| Car screen (Android Auto) | Any app can try to connect; only Google's own car hosts are answered, checked by their signature. Shows today and this week, no names, pay or notes |
| Opening the app | Optional app lock (fingerprint, face or screen lock) |
| Backup files | Optional password (AES-256) |
| Check in / out | Only you: widget, notification and shortcut buttons are private; the Quick Settings tile asks to unlock first |
| Lock screen | Notifications show only a title, never times or hours |
| Files you share | Reports are shared through Android's file sharing, one file at a time, only when you tap Share |

## Checked automatically on every change (CI)

The unit tests, the device tests on Android 6, 11, 17 and a small Android 16 phone and, on the real shrunk
release build, `.github/smoke.sh`, which acts like another app on the phone:

- the private shortcut screen, widget and notification buttons can't be triggered from outside
- the "check in/out" action sent to the main screen does nothing
- fake "phone restarted" messages are refused
- report files can't be read through the app's file provider
- only the system can use the Quick Settings tile
- fake widget updates with made-up widget ids are ignored
- the app is not debuggable, its files can't be read, it has no internet permission

Plus: damaged entries files are detected (checksum) and kept aside instead of being read as wrong
hours; backup files are size-limited, depth-limited and every value is checked; spreadsheet
exports can't run formulas.

## Fixed in the 3.2 review

| Finding | Severity | Fix |
| --- | --- | --- |
| On Android 6, any app could start the Quick Settings tile service (Android 6 has no tiles and doesn't enforce its permission), which crashed Work Log | Medium (crash on demand) | The tile is switched off on Android 6 |
| A backup file nested thousands of levels deep could crash the app while being read | Low (you pick the file) | Such files are refused before reading |
| Fake widget updates could name widget ids that aren't Work Log's | Low | Only the app's own widgets are drawn |

## Added in 3.3
- **Watch messages** (`WearListener`): the only new component other apps' system services can reach.
  Google Play services delivers messages only from the same app, signed with the same key, on a
  paired watch. It accepts two fixed messages ("hello", "toggle") and reads no data from them.
- **Weekly backup** (`BackupJob`): only the system's job scheduler can start it
  (`BIND_JOB_SERVICE`). It writes only to the folder the user picked; turning it off releases
  the app's access to that folder.
- **No internet**: the manifest explicitly removes `INTERNET` even if a library asks for it.
- Notes are limited to 200 characters, names and job names to 40–80; backups with bad values
  (rates, more than 20 jobs) are refused.

## Added in 3.4
- **Payslips** are copied into the app's private storage only, never into shared storage, and are left
  out of Android's device backup and phone-to-phone transfer. The app's own backup keeps only the
  numbers (not the pictures). PDFs are opened with Android's built-in PDF reader; files over 15 MB are refused.
- **Password-protected backups**: AES-256-GCM, key from the password with PBKDF2-HMAC-SHA256
  (120,000 rounds, random salt). A wrong password or a changed byte fails instead of restoring bad data.
  The password (for the weekly backups) is stored encrypted with a key kept in the Android Keystore,
  and is left out of device backups.
- **App lock**: fingerprint, face or the screen lock after a minute away; while locked, screens are
  hidden from the recent-apps view and screenshots.
- **Import** reads CSV / .xlsx without any library; size and row limits, and a guard against "zip bombs".
- Opening the Form 135 page uses the phone's browser; the app itself still has no internet permission.

## Added in 3.8
- **Workplaces in backup files**: a backup now holds the auto check-in workplaces, so they move to a new
  phone. Anyone who can open the file can see where you work: set a backup password if you keep it in a
  shared or cloud folder. Restoring never turns auto check-in on by itself.
- **Undo of a restore** now also brings back payslips, pay settings and workplaces. Its file stays in the
  app's private folder and is left out of Android's device backup.
- **Undo of a delete** can no longer replace a newer entry, and every change to the entries reads and
  writes in one locked step, so a check-in from the watch can't get lost.
- **Turning the phone sideways** no longer crashes the app (3.7). A test now compares the two layouts,
  and CI turns the phone.

## Known limits

- Data on the phone is protected by Android's app sandbox and the phone's own encryption. The app lock
  hides the screens; it doesn't encrypt the entries separately.
- Auto check-in uses Google Play services on the phone for geofencing.
- If you turned on Android's device backup, your entries (not the workplace) are part of your
  personal Google backup.

Report a problem: open a private issue in this repository.
