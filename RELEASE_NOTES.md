**Install:** download `WorkLog.apk` below and open it on your phone. It installs as an update and keeps your entries, settings and widgets. `WorkLog.aab` is the bundle for Google Play.

What's new in 3.2: **thin and light, safer**
- **3× smaller:** the app download is 2.3 MB (was 7.5 MB). Unused library code and resources are removed, only English and Hebrew are included, fonts are trimmed to the letters the app uses, pictures are WebP
- **Lighter storage:** your entries are now in one compact file, about 10 bytes per entry instead of about 70, written safely (a crash mid-save can't leave half a file) and checked with a checksum, so a damaged file is never read as wrong hours. Your existing entries move over automatically the first time you open 3.2
- **Less work:** entries are read once and kept in memory; the screen only redraws text that changed; settings no longer grow by one line every day
- **Security fixes:** on Android 6, another app could make Work Log crash through the Quick Settings tile (the tile is now off on Android 6, which has no tiles); a deliberately broken backup file could crash it while being read; fake widget messages are ignored

Tested: 42 automated tests on each of Android 6, 11, 17 and a small phone, 35 unit tests, and a QA + security run on the shrunk release build itself (taps through the app; checks that other apps can't check you in or out, read your files or reports, or use the tile); release check updates over 3.1 on Android 17 and installs on Android 6.
