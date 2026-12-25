**Install:** download `WorkLog.apk` below and open it on your phone. It installs as an update over 3.7 and keeps your entries, settings and widgets. `WorkLog-wear.apk` is the optional Wear OS app. `WorkLog.aab` is the bundle for Google Play.

What's new in 3.8:

**Fixed**
- 3.7 crashed when the phone was turned sideways. Sideways now shows today's goal as a ring too, and fits small phones.
- Undo after deleting an entry can't replace a newer check-in any more, and a check-in from the watch can't get lost while the phone is saving.
- When the week's goal was already reached, the next work day said "0h 00m left". It now says the goal is reached.
- Undo after restoring a backup now also brings back your payslips and pay settings.

**Better**
- **Night shifts into the rest day:** the 150% of the rest day and holidays goes by the clock. A Friday night shift gets it from midnight, and a Saturday night shift until midnight. This also changes the pay estimate of past months with such shifts.
- **Backups include your workplaces**, so automatic check-in moves to a new phone (turn it on there once). The file then shows where you work: set a backup password if you keep it in a shared or cloud folder.

Tested: 60 automated tests on each of Android 6, 11, 16 (small phone) and 17, 59 unit tests, and the QA + security run on the release build; the release check updates over 3.7 on Android 17 and installs on Android 6.
