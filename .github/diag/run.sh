#!/bin/bash
# Buka tiap tab di emulator dan catat crash.
PKG=com.emrobinso.overlaycalc
adb root; adb wait-for-device
adb install -r -g app/build/outputs/apk/debug/app-debug.apk
adb shell appops set $PKG SYSTEM_ALERT_WINDOW allow
adb shell am start -W -n $PKG/.MainActivity
fail=0
for mode in 6 7 8; do
  adb shell am force-stop $PKG
  adb logcat -b all -c
  adb shell "mkdir -p /data/data/$PKG/shared_prefs && echo '<map><int name=\"mode\" value=\"$mode\" /></map>' > /data/data/$PKG/shared_prefs/overlaycalc_prefs.xml && chown -R \$(stat -c %u:%g /data/data/$PKG) /data/data/$PKG/shared_prefs && restorecon -R /data/data/$PKG"
  adb shell am start -W -n $PKG/.MainActivity >/dev/null
  adb shell am start-foreground-service -n $PKG/.OverlayService
  sleep 12
  adb exec-out screencap -p > shot-$mode.png
  echo "===== MODE $mode"
  if adb logcat -b crash -d | grep -q .; then adb logcat -b crash -d | head -60; fail=1; else echo "tanpa crash; pid=$(adb shell pidof $PKG)"; fi
done
exit $fail
