#!/bin/bash
# Buka tiap tab di emulator dan catat crash.
PKG=com.emrobinso.overlaycalc
adb root; adb wait-for-device
adb install -r -g app/build/outputs/apk/debug/app-debug.apk
adb shell appops set $PKG SYSTEM_ALERT_WINDOW allow
adb shell am start -W -n $PKG/.MainActivity
fail=0
for t in 6:0 7:0 7:1 7:2 7:3 7:4 7:5 8:0 8:1 8:2 8:3; do
  mode=${t%:*}; sub=${t#*:}
  adb shell am force-stop $PKG
  adb logcat -b all -c
  adb shell "mkdir -p /data/data/$PKG/shared_prefs && echo '<map><int name=\"mode\" value=\"$mode\" /><int name=\"kb_tab\" value=\"$sub\" /><int name=\"ai_tab\" value=\"$sub\" /></map>' > /data/data/$PKG/shared_prefs/overlaycalc_prefs.xml && chown -R \$(stat -c %u:%g /data/data/$PKG) /data/data/$PKG/shared_prefs && restorecon -R /data/data/$PKG"
  adb shell am start -W -n $PKG/.MainActivity >/dev/null
  adb shell am start-foreground-service -n $PKG/.OverlayService
  sleep 12
  adb exec-out screencap -p > shot-$mode-$sub.png
  echo "===== MODE $mode SUB $sub"
  if adb logcat -b crash -d | grep -q .; then adb logcat -b crash -d | head -25; fail=1; else echo "tanpa crash; pid=$(adb shell pidof $PKG)"; fi
done
exit $fail
