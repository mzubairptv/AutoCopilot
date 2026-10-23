#!/usr/bin/env bash
# Runs INSIDE reactivecircus/android-emulator-runner, after the AAOS emulator has booted on the
# GitHub-hosted runner. Never run on a developer machine — it expects the CI emulator on adb.
#
# 1. Proves the booted device is Android Automotive (fails otherwise: a phone or tablet image is
#    never reported as an AAOS result).
# 2. Runs ONLY the classes named in TEST_CLASSES (default: MockRungDeviceTest and
#    InputRowLayoutDeviceTest), one Gradle connected run per class, each class's JUnit XML + HTML
#    report copied to ci-artifacts/test-results/<class>/.
# 3. Captures logcat, device properties and screenshots into ci-artifacts/ whatever the outcome.
set -u

OUT=ci-artifacts
mkdir -p "$OUT"

adb wait-for-device
adb shell getprop > "$OUT/device-getprop.txt"
adb shell pm list features > "$OUT/device-features.txt"
{
  echo "ro.build.version.sdk=$(adb shell getprop ro.build.version.sdk | tr -d '\r')"
  echo "ro.build.characteristics=$(adb shell getprop ro.build.characteristics | tr -d '\r')"
  echo "ro.product.model=$(adb shell getprop ro.product.model | tr -d '\r')"
  echo "ro.build.fingerprint=$(adb shell getprop ro.build.fingerprint | tr -d '\r')"
  echo "abi=$(adb shell getprop ro.product.cpu.abi | tr -d '\r')"
  echo "display=$(adb shell wm size | tr -d '\r')"
} | tee "$OUT/device-summary.txt"

if ! grep -q "feature:android.hardware.type.automotive" "$OUT/device-features.txt"; then
  echo "::error::Booted device does not declare android.hardware.type.automotive - NOT an AAOS target. Refusing to run."
  exit 2
fi
echo "AAOS confirmed: android.hardware.type.automotive is declared."

# The AAOS emulator has several displays, so `exec-out screencap` prefixes a warning to the PNG
# on stdout. Capture to a device file and pull it instead.
shot() {
  adb shell screencap -p "/data/local/tmp/$1.png" > /dev/null 2>&1     && adb pull "/data/local/tmp/$1.png" "$OUT/screen-$1.png" > /dev/null 2>&1 || true
}

adb logcat -c || true
adb logcat -v threadtime > "$OUT/logcat.txt" 2>&1 &
LOGCAT_PID=$!

shot before-tests

# One connected run PER CLASS. A comma-separated `class=A,B` filter reached the runner as a single
# class on run 39825471567 (4 tests ran; InputRowLayoutDeviceTest was dropped), so the classes are
# not combined into one filter. Each run's results are copied out before the next overwrites them.
#
# The classes come from the workflow_dispatch input (TEST_CLASSES); each name must be a bare
# identifier in com.aurocopilot.aaos. A class gets at most CLASS_TIMEOUT_S, so one hung suite costs
# a bounded slice of the run instead of the whole job (a timeout is recorded as a failure).
CLASSES="${TEST_CLASSES:-MockRungDeviceTest InputRowLayoutDeviceTest}"
CLASS_TIMEOUT_S=1200
for CLASS in $CLASSES; do
  case "$CLASS" in
    *[!A-Za-z0-9_]*|"") echo "::error::Invalid test class name '$CLASS'"; exit 3 ;;
  esac
done
echo "Test classes: $CLASSES" | tee "$OUT/test-classes.txt"

TEST_EXIT=0
for CLASS in $CLASSES; do
  rm -rf aaos-shell/build/outputs/androidTest-results/connected aaos-shell/build/reports/androidTests/connected
  timeout "$CLASS_TIMEOUT_S" ./gradlew :aaos-shell:connectedDebugAndroidTest \
    -Pandroid.testInstrumentationRunnerArguments.class=com.aurocopilot.aaos.$CLASS \
    --stacktrace
  CLASS_EXIT=$?
  if [ "$CLASS_EXIT" -eq 124 ]; then echo "::error::$CLASS exceeded ${CLASS_TIMEOUT_S}s"; fi
  if [ "$CLASS_EXIT" -ne 0 ]; then TEST_EXIT=$CLASS_EXIT; fi
  echo "$CLASS: connectedDebugAndroidTest exit code $CLASS_EXIT" | tee -a "$OUT/test-exit-code.txt"
  mkdir -p "$OUT/test-results/$CLASS/report"
  cp -r aaos-shell/build/outputs/androidTest-results/connected/. "$OUT/test-results/$CLASS/" 2>/dev/null || true
  cp -r aaos-shell/build/reports/androidTests/connected/. "$OUT/test-results/$CLASS/report/" 2>/dev/null || true
done

# Best-effort visual evidence only (not a test): install the debug app and launch it on the AAOS
# display. The connected task uninstalls its APKs when it finishes.
adb install -r aaos-shell/build/outputs/apk/debug/aaos-shell-debug.apk > "$OUT/app-install.txt" 2>&1 || true
adb shell am start -W -n com.aurocopilot.aaos/.AuroCopilotActivity > "$OUT/app-launch.txt" 2>&1 || true
sleep 8
shot app-launched

kill "$LOGCAT_PID" 2>/dev/null || true
exit "$TEST_EXIT"
