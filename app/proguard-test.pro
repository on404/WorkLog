# Device tests call the app's code directly: keep it whole and readable in the test build.
# Libraries are shrunk exactly as in the release build.
-keep class io.github.on404.worklog.** { *; }
-dontobfuscate
