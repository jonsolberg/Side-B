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
# name:screen:theme
for spec in main:main:dark mixer:mixer:dark eq:eq:dark fx:fx:dark export:export:dark projects:projects:dark \
            manual:manual:dark about:about:dark light:main:light light-mixer:eq:light \
            speed:speed:dark tuner:tuner:dark settings:settings:dark tempo:tempo:dark bank2:bank2:dark select:select:dark timing:timing:dark audio:audio:dark input:input:dark markers:markers:dark \
            takes:takes:dark edit:edit:dark trackmenu:track:dark pedals:pedals:dark markermenu:markermenu:dark; do
  IFS=: read name shot theme <<< "$spec"
  adb shell am start -S -W -n $PKG/.MainActivity --ez demo true --es shot $shot --es theme $theme
  sleep 9
  adb shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS >/dev/null
  sleep 1
  adb exec-out screencap -p > docs/screenshot-$name.png
done
# Touch tests: a quick swipe that starts on a knob scrolls the page; touch-and-hold then drag turns the knob.
adb shell am start -S -W -n $PKG/.MainActivity --ez demo true --es shot none --es theme dark
sleep 8
adb shell input swipe 112 1460 112 600 120
sleep 2
adb exec-out screencap -p > docs/test-swipe.png
adb shell am start -S -W -n $PKG/.MainActivity --ez demo true --es shot none --es theme dark
sleep 8
adb shell input motionevent DOWN 330 1460
sleep 0.6
adb shell input motionevent MOVE 330 1400
adb shell input motionevent MOVE 330 1300
adb shell input motionevent MOVE 330 1250
adb exec-out screencap -p > docs/test-hold.png
adb shell input motionevent UP 330 1250
adb logcat -d -s AndroidRuntime:E > docs/crash.log || true
ls -la docs
