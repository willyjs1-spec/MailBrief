#!/usr/bin/env bash
# Runs on the Android emulator in CI: instrumented tests, a cold-start smoke test, crash scan, screenshots.
set -uo pipefail
PKG=com.willy.mailbrief
OUT=ci-results
mkdir -p "$OUT/shots"

# Let the freshly booted emulator settle (launcher, Play services) before testing.
adb wait-for-device
until [ "$(adb shell getprop sys.boot_completed | tr -d '\r')" = "1" ]; do sleep 2; done
sleep 60
adb shell input keyevent 82
adb logcat -c

# 0) Install the APK exactly as a user would (sideload), then open it from the launcher
APK=app/build/outputs/apk/standard/debug/app-standard-debug.apk
adb install "$APK" 2>&1 | tee "$OUT/install.txt"
grep -q "^Success" "$OUT/install.txt"; INSTALL_EXIT=$?
adb shell dumpsys package $PKG | grep -E "versionName|targetSdk|minSdk|signatures" >> "$OUT/install.txt" || true
adb shell monkey -p $PKG -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1
sleep 8
FIRST_PID=$(adb shell pidof $PKG | tr -d '\r')
adb exec-out screencap -p > "$OUT/shots/first-launch-after-install.png"

# 1) Instrumented tests (keep the app installed so the smoke test can reuse it)
gradle :app:connectedStandardDebugAndroidTest -Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true --stacktrace 2>&1 | tee "$OUT/connected-test.log"
TEST_EXIT=${PIPESTATUS[0]}

# 2) Cold start like a user: launch from the launcher intent, wait, check the process is alive
adb shell am force-stop $PKG
adb shell monkey -p $PKG -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1
sleep 8
PID=$(adb shell pidof $PKG | tr -d '\r')
adb exec-out screencap -p > "$OUT/shots/cold-start.png"

# 3) Collect screenshots, reports, logs
adb pull "/sdcard/Android/data/$PKG/files/shots/." "$OUT/shots/" >/dev/null 2>&1 || true
cp -r app/build/reports/androidTests "$OUT/android-test-report" 2>/dev/null || true
adb logcat -d > "$OUT/logcat.txt"
grep -n -A 25 "FATAL EXCEPTION" "$OUT/logcat.txt" | grep -v "^--$" > "$OUT/crashes.txt" || true
grep -E "E AndroidRuntime|ANR in $PKG" "$OUT/logcat.txt" >> "$OUT/crashes.txt" || true

{
  echo "user_install_exit=$INSTALL_EXIT"
  echo "first_launch_pid=${FIRST_PID:-none}"
  echo "instrumented_tests_exit=$TEST_EXIT"
  echo "cold_start_pid=${PID:-none}"
  echo "crash_lines=$(wc -l < "$OUT/crashes.txt")"
  echo "greenmail_reachable_from_host=$( (echo > /dev/tcp/127.0.0.1/3143) 2>/dev/null && echo yes || echo no)"
  echo "android=$(adb shell getprop ro.build.version.release | tr -d '\r') sdk=$(adb shell getprop ro.build.version.sdk | tr -d '\r')"
} | tee "$OUT/summary.txt"

[ "$INSTALL_EXIT" -eq 0 ] && [ -n "${FIRST_PID:-}" ] && [ "$TEST_EXIT" -eq 0 ] && [ -n "${PID:-}" ] && [ ! -s "$OUT/crashes.txt" ]
