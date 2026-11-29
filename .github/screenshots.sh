#!/bin/bash
# Runs inside the emulator job: installs the debug APK and captures the README screenshots.
set -x
PKG=se.jonsolberg.sideb
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell pm grant $PKG android.permission.RECORD_AUDIO
adb shell settings put global sysui_demo_allowed 1
adb shell am broadcast -a com.android.systemui.demo -e command enter
adb shell am broadcast -a com.android.systemui.demo -e command clock -e hhmm 1200
adb shell am broadcast -a com.android.systemui.demo -e command notifications -e visible false
adb shell am broadcast -a com.android.systemui.demo -e command battery -e level 100 -e plugged false
adb shell am broadcast -a com.android.systemui.demo -e command network -e wifi show -e level 4 -e mobile hide
adb shell settings put global hide_error_dialogs 1
sleep 45   # let the launcher settle, so it doesn't pop an "isn't responding" dialog
adb shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS
mkdir -p docs
for s in main mixer eq fx export projects; do
  adb shell am start -S -W -n $PKG/.MainActivity --ez demo true --es shot $s
  sleep 8
  adb shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS >/dev/null
  sleep 1
  adb exec-out screencap -p > docs/screenshot-$s.png
done
adb logcat -d -s AndroidRuntime:E > docs/crash.log || true
ls -la docs
