#!/usr/bin/env bash
# Runs on the CI emulator against the shrunk (R8) build that users get.
# 1. QA: taps through the real app (check in/out, settings, PDF + Excel download, add entry).
# 2. Security: tries to reach the app's private parts from outside, as another app would.
#    The adb shell user has MORE rights than any app, so whatever it can't do, apps can't either.
# Writes PASS/FAIL lines to <out>/smoke.txt and <out>/SMOKE_FAILED if anything failed.
OUT="$1"
PKG=io.github.on404.worklog
R="$OUT/smoke.txt"
mkdir -p "$OUT"
: > "$R"
FAILED=0

# The screen dump needs a moment without changes; the live timer ticks every second, so retry.
ui() {
  local x
  for _ in 1 2 3 4 5 6; do
    adb shell rm -f /sdcard/ui.xml > /dev/null 2>&1
    adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1
    x=$(adb shell cat /sdcard/ui.xml 2>/dev/null)
    if echo "$x" | grep -q "</hierarchy>"; then echo "$x" | tr '>' '\n'; return 0; fi
    sleep 1
  done
  return 1
}
log() { echo "      $1: $(echo "$2" | tr '\n' ' ' | cut -c1-160)" >> "$R"; }
node() { ui | grep "resource-id=\"$PKG:id/$1\"" | head -1; }
text_of() { node "$1" | sed -n 's/.* text="\([^"]*\)".*/\1/p'; }
# Busy emulators can be slow to show a dialog: look again for a few seconds.
has_text() { for _ in 1 2 3 4 5; do ui | grep -qF "text=\"$1\"" && return 0; sleep 1; done; return 1; }
seen() { for _ in 1 2 3 4 5; do ui | grep -qE "$1" && return 0; sleep 1; done; return 1; }
tap_bounds() {
  local b
  b=$(echo "$1" | sed -n 's/.*bounds="\[\([0-9]*\),\([0-9]*\)\]\[\([0-9]*\),\([0-9]*\)\]".*/\1 \2 \3 \4/p')
  set -- $b
  [ -n "$4" ] || return 1
  adb shell input tap $(( ($1 + $3) / 2 )) $(( ($2 + $4) / 2 ))
  sleep 2
}
tap_id() { for _ in 1 2 3; do tap_bounds "$(node "$1")" && return 0; sleep 1; done; return 1; }
tap_text() { for _ in 1 2 3; do tap_bounds "$(ui | grep -F "text=\"$1\"" | head -1)" && return 0; sleep 1; done; return 1; }
check() {
  if eval "$2"; then echo "PASS  $1" >> "$R"; else
    echo "FAIL  $1" >> "$R"; FAILED=1
    # a picture of the screen at the moment it failed
    adb exec-out screencap -p > "$(dirname "$R")/fail_$(echo "$1" | tr -c 'a-zA-Z0-9' _ | cut -c1-40).png" 2>/dev/null || true
  fi
}
# Checked in or out? While checked in the app shows its "At work" notification (id 43).
# (The screen dump can't be used on the main page then: the live timer changes it every second.)
# (Only active notifications: the dump also lists recently removed ones, which don't count.)
state() {
  if adb shell dumpsys notification 2>/dev/null | grep "NotificationRecord(" | grep -qF "|$PKG|43|"; then echo in; else echo out; fi
}
# Taps a view found through the activity's view list (works while the timer ticks).
tap_view() {
  local xy
  xy=$(adb shell dumpsys activity top 2>/dev/null | python3 "$(dirname "$0")/viewpos.py" "$1") || return 1
  adb shell input tap $xy
  sleep 3
}
toggle_main() { tap_view mainButton; }
crashes() { adb logcat -d -b crash 2>/dev/null | grep -c "$PKG"; }
swipe_next() { adb shell input swipe 900 1000 150 1000 500; sleep 2; }

scroll_to() { for i in 1 2 3 4 5 6 7 8 9 10 11 12; do ui | grep -q "id/$1\"" && { clear_bar; return 0; }; adb shell input swipe 500 1500 500 700 300; sleep 1; done; return 1; }
# what was just found can still be behind the navigation bar, where a tap would go Home: move it up a little
clear_bar() { adb shell input swipe 500 1300 500 1000 400; sleep 1; }
# First start shows a few tips once: close them
close_tips() { local n; n=$(ui | grep -E 'text="Let.s go"' | head -1); [ -n "$n" ] && tap_bounds "$n"; true; }

adb logcat -c -b crash 2>/dev/null || true
adb shell am force-stop $PKG
adb shell am start -W -n $PKG/.MainActivity > /dev/null
sleep 6
close_tips

echo "== QA (shrunk release build) ==" >> "$R"
check "app opens (main button found)" 'adb shell dumpsys activity top | python3 "$(dirname "$0")/viewpos.py" mainButton > /dev/null'
adb shell dumpsys activity top > "$OUT/activity_top.txt" 2>&1
S1=$(state)
toggle_main
S2=$(state)
check "tap the big button: checked $S1 -> $S2" '[ "$S2" != "$S1" ]'
toggle_main
S3=$(state)
check "tap again: back to checked $S1" '[ "$S3" = "$S1" ]'

ROOT=$(adb shell id 2>/dev/null | grep -c "uid=0")
if [ "$ROOT" != "0" ]; then
  echo "== Security: SKIPPED here (adb runs as root on this test image, so it can open anything;" >> "$R"
  echo "   the same checks run on the Android 11, 16 and 17 images where adb is a normal user) ==" >> "$R"
else
echo "== Security: other apps can't check you in or out ==" >> "$R"
OUTP=$(adb shell am start -n $PKG/.ShortcutActivity -a $PKG.action.SHORTCUT_TOGGLE 2>&1)
check "private shortcut screen refuses outside callers" 'echo "$OUTP" | grep -qiE "not exported|Permission Denial|SecurityException"'
log "am start ShortcutActivity" "$OUTP"
adb shell am start -n $PKG/.MainActivity -a $PKG.action.SHORTCUT_TOGGLE > /dev/null 2>&1; sleep 3
check "toggle action sent to the main screen does nothing" '[ "$(state)" = "$S1" ]'
adb shell am broadcast -n $PKG/.WidgetActionReceiver -a $PKG.action.TOGGLE_CHECK_IN > /dev/null 2>&1
adb shell am broadcast -n $PKG/.WidgetActionReceiver -a $PKG.action.CHECK_OUT > /dev/null 2>&1
adb shell am broadcast -n $PKG/.WidgetActionReceiver -a $PKG.action.UNDO_AUTO > /dev/null 2>&1
sleep 3
adb shell am start -n $PKG/.MainActivity > /dev/null 2>&1; sleep 3
check "widget/notification buttons can't be pressed from outside" '[ "$(state)" = "$S1" ]'
OUTB=$(adb shell am broadcast -a android.intent.action.BOOT_COMPLETED -n $PKG/.RescheduleReceiver 2>&1)
# Apps can never send this system message. Older Android lets adb (more rights than apps) send it;
# then it must at least be harmless: it only sets the reminders again.
sleep 2
check "fake 'phone restarted' message is refused or harmless" 'echo "$OUTB" | grep -qiE "Permission Denial|SecurityException|not allowed" || [ "$(crashes)" = "0" ]'
log "am broadcast BOOT_COMPLETED" "$OUTB"
OUTF=$(adb shell content query --uri content://$PKG.fileprovider/reports/work_report_2026-11.pdf 2>&1)
check "report files can't be read through the app's file provider" 'echo "$OUTF" | grep -qiE "Denial|not exported|SecurityException|Exception|No content provider"'
log "content query fileprovider" "$OUTF"
OUTT=$(adb shell am startservice -n $PKG/.CheckInTileService 2>&1)
sleep 2
check "Quick Settings tile can only be used by the system" '(echo "$OUTT" | grep -qiE "permission|Denial|Error|not found|disabled") && [ "$(crashes)" = "0" ]'
log "am startservice tile" "$OUTT"
adb shell am broadcast -n $PKG/.CheckInWidget -a android.appwidget.action.APPWIDGET_UPDATE --eia appWidgetIds 1,2,3,999999 > /dev/null 2>&1
adb shell am broadcast -n $PKG/.MonthWidget -a android.appwidget.action.APPWIDGET_UPDATE --eia appWidgetIds -5,0,7 > /dev/null 2>&1
adb shell am broadcast -n $PKG/.TodayGoalWidget -a android.appwidget.action.APPWIDGET_UPDATE --eia appWidgetIds 4,8 > /dev/null 2>&1
sleep 3
check "fake widget updates with made-up ids don't crash it" '[ "$(crashes)" = "0" ]'

echo "== Security: the app's data stays private ==" >> "$R"
OUTR=$(adb shell run-as $PKG ls 2>&1)
check "not debuggable (run-as refused)" 'echo "$OUTR" | grep -qiE "not debuggable|unknown package|is not an application"'
log "run-as" "$OUTR"
OUTL=$(adb shell ls /data/data/$PKG/files 2>&1)
check "app files not readable from outside" 'echo "$OUTL" | grep -qiE "Permission denied|No such file"'
log "ls app files" "$OUTL"
FLAGS=$(adb shell dumpsys package $PKG | grep -E "pkgFlags|flags=" | head -3)
check "no DEBUGGABLE flag" '! echo "$FLAGS" | grep -q DEBUGGABLE'
PERMS=$(adb shell dumpsys package $PKG | grep -E "android.permission.INTERNET" | head -1)
check "no internet permission" '[ -z "$PERMS" ]'
fi

echo "== QA: break ==" >> "$R"
[ "$(state)" = "in" ] && toggle_main
if [ "$(state)" = "out" ]; then
  toggle_main
  tap_view breakButton
  check "take a break: checked out" '[ "$(state)" = "out" ]'
  check "button says END BREAK" 'has_text "END BREAK"'
  toggle_main
  check "end the break: checked in again" '[ "$(state)" = "in" ]'
  toggle_main
fi

echo "== QA: pages, settings, downloads ==" >> "$R"
swipe_next
tap_id settingsButton
check "settings page opens" 'seen "id/settingsToolbar"'
mkdir -p "$OUT/shots"
adb exec-out screencap -p > "$OUT/shots/settings_1.png"
check "Pay & tax opens from Settings" 'scroll_to payTaxButton && tap_id payTaxButton && seen "id/payToolbar"'
adb exec-out screencap -p > "$OUT/shots/pay_1.png"
adb shell input swipe 500 1500 500 500 300; sleep 1
adb exec-out screencap -p > "$OUT/shots/pay_2.png"
adb shell input keyevent 4; sleep 2
check "battery saver mode is offered" 'scroll_to ecoSwitch'
adb shell input keyevent 4; sleep 2
# (a keyboard may take the first Back)
ui | grep -q "id/settingsToolbar" && { adb shell input keyevent 4; sleep 2; }
swipe_next
tap_id downloadButton
check "download offers PDF / Excel / CSV" 'has_text "PDF report" && has_text "Excel (.xlsx)" && has_text "CSV"'
tap_text "PDF report"
check "PDF report saved" 'seen "Report saved"'
tap_text "Close"
tap_id downloadButton
tap_text "Excel (.xlsx)"
check "Excel file saved" 'seen "work_report_.*xlsx"'
tap_text "Close"
tap_id monthHeatmap
check "tap a calendar day: day actions" 'has_text "Mark as vacation"'
adb shell input keyevent 4; sleep 2
swipe_next
tap_id addButton
check "add entry opens the entry sheet" 'seen "id/sheetSave"'
adb shell input keyevent 4; sleep 2
adb shell input keyevent 4; sleep 2

# Android 12+: "Colours from my wallpaper" recolours the whole app (pictures of every page), then off again
SDK=$(adb shell getprop ro.build.version.sdk | tr -d '\r')
wallpaper_switch() {
  tap_id settingsButton; sleep 2
  scroll_to wallpaperSwitch
  tap_id wallpaperSwitch; sleep 3
  adb shell input keyevent 4; sleep 3
}
if [ "$SDK" -ge 31 ]; then
  echo "== QA: colours from the wallpaper ==" >> "$R"
  mkdir -p "$OUT/shots"
  adb shell am force-stop $PKG; adb shell am start -W -n $PKG/.MainActivity > /dev/null; sleep 5
  swipe_next
  wallpaper_switch
  adb shell input swipe 150 1000 900 1000 500; sleep 2          # back to the main page
  adb exec-out screencap -p > "$OUT/shots/you_1_main.png"
  for n in 2_week 3_month 4_entries; do swipe_next; adb exec-out screencap -p > "$OUT/shots/you_$n.png"; done
  adb shell cmd uimode night yes; sleep 4
  adb exec-out screencap -p > "$OUT/shots/you_dark_4_entries.png"
  adb shell input swipe 150 1000 900 1000 500; sleep 2
  adb exec-out screencap -p > "$OUT/shots/you_dark_3_month.png"
  adb shell cmd uimode night no; sleep 4
  adb shell am force-stop $PKG; adb shell am start -W -n $PKG/.MainActivity > /dev/null; sleep 5
  swipe_next
  wallpaper_switch                                               # off again for the other pictures
  check "wallpaper colours on and off without problems" '[ "$(crashes)" = "0" ]'
fi
# Turned sideways: the pages have their own layouts there
echo "== QA: sideways ==" >> "$R"
mkdir -p "$OUT/shots"
adb shell settings put system accelerometer_rotation 0
adb shell settings put system user_rotation 1; sleep 3
adb shell am force-stop $PKG; adb shell am start -W -n $PKG/.MainActivity > /dev/null; sleep 6
# the app's window is wider than high (an emulator can miss the turn: ask again)
is_sideways() { ui | grep -o 'bounds="\[0,0\]\[[0-9]*,[0-9]*\]"' | head -1 | tr -c '0-9' ' ' | awk '{exit !($3>$4)}'; }
for i in 1 2 3; do
  is_sideways && break
  adb shell settings put system user_rotation 0; sleep 2
  adb shell settings put system accelerometer_rotation 0; adb shell settings put system user_rotation 1; sleep 5
done
check "the phone turned sideways" 'is_sideways'
adb exec-out screencap -p > "$OUT/shots/sideways_1_main.png"
check "opens sideways and shows today's goal" 'seen "id/todayRing"'
check "no crash sideways" '[ "$(crashes)" = "0" ]'
adb shell settings put system user_rotation 0; sleep 3
# How fast the app opens from cold (for information; the start-up profile makes it faster)
adb shell am force-stop $PKG; sleep 2
echo "INFO  cold start: $(adb shell am start -W -n $PKG/.MainActivity 2>/dev/null | grep -E '^TotalTime' | tr -d '\r')" >> "$R"
sleep 3
check "no crashes during the whole run" '[ "$(crashes)" = "0" ]'

adb logcat -d -b crash > "$OUT/smoke_crash_log.txt" 2>&1 || true
[ "$FAILED" = 1 ] && echo failed > "$OUT/SMOKE_FAILED"
cat "$R"
exit 0
