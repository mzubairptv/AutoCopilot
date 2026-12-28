#!/usr/bin/env bash
# Runs INSIDE reactivecircus/android-emulator-runner, after the AAOS emulator has booted on the
# GitHub-hosted runner. Never run on a developer machine — it expects the CI emulator on adb.
#
# 1. Proves the booted device is Android Automotive (fails otherwise: a phone or tablet image is
#    never reported as an AAOS result), and that the display matches DISPLAY_PRESET when one is
#    set (the layout floors are only meaningful on the configuration they were measured on).
# 2. Runs ONLY the classes named in TEST_CLASSES (default: MockRungDeviceTest and
#    InputRowLayoutDeviceTest), one Gradle connected run per class, each class's JUnit XML + HTML
#    report copied to ci-artifacts/test-results/<class>/.
# 3. Captures logcat, device properties and screenshots into ci-artifacts/ whatever the outcome,
#    including the ScreenTourDeviceTest captures (pulled from /data/local/tmp/aurocopilot-tour).
set -u

OUT=ci-artifacts
APP_ID=com.aurocopilot.aaos
mkdir -p "$OUT"

adb wait-for-device
adb shell getprop > "$OUT/device-getprop.txt"
adb shell pm list features > "$OUT/device-features.txt"
adb shell cat /proc/cpuinfo > "$OUT/device-cpuinfo.txt" || true   # which fast instructions the engine could use
WM_SIZE=$(adb shell wm size | tr -d '\r')
WM_DENSITY=$(adb shell wm density | tr -d '\r')
{
  echo "ro.build.version.sdk=$(adb shell getprop ro.build.version.sdk | tr -d '\r')"
  echo "ro.build.characteristics=$(adb shell getprop ro.build.characteristics | tr -d '\r')"
  echo "ro.build.type=$(adb shell getprop ro.build.type | tr -d '\r')"
  echo "ro.product.model=$(adb shell getprop ro.product.model | tr -d '\r')"
  echo "ro.build.fingerprint=$(adb shell getprop ro.build.fingerprint | tr -d '\r')"
  echo "abi=$(adb shell getprop ro.product.cpu.abi | tr -d '\r')"
  echo "display=$(echo "$WM_SIZE" | tr '\n' ' ')"
  echo "density=$(echo "$WM_DENSITY" | tr '\n' ' ')"
  echo "display_info=$(adb shell dumpsys display | grep -m3 -oE 'density [0-9]+|densityDpi=[0-9]+' | tr '\n' ' ')"
  echo "display_preset=${DISPLAY_PRESET:-profile default}"
  echo "emulator_audio=${EMULATOR_AUDIO:-false}"
} | tee "$OUT/device-summary.txt"

if [ "${EXPECT_AUTOMOTIVE:-true}" = "true" ]; then
  if ! grep -q "feature:android.hardware.type.automotive" "$OUT/device-features.txt"; then
    echo "::error::Booted device does not declare android.hardware.type.automotive - NOT an AAOS target. Refusing to run."
    exit 2
  fi
  echo "AAOS confirmed: android.hardware.type.automotive is declared." | tee -a "$OUT/device-summary.txt"
else
  # The head-unit build (-Paaos.vehicleSource=OBD_ADAPTER) targets plain Android 12+; this entry
  # must NOT be an automotive image, and its results are never reported as AAOS results.
  if grep -q "feature:android.hardware.type.automotive" "$OUT/device-features.txt"; then
    echo "::error::EXPECT_AUTOMOTIVE=false but the device is an automotive image."
    exit 2
  fi
  echo "PLAIN ANDROID target (head-unit build): not an AAOS device, by design." | tee -a "$OUT/device-summary.txt"
fi
echo "gradle_props=${GRADLE_PROPS:-none}" | tee -a "$OUT/device-summary.txt"

if [ "${DISPLAY_PRESET:-}" = "1408x792" ] && ! echo "$WM_SIZE" | grep -q "1408x792"; then
  echo "::error::DISPLAY_PRESET=1408x792 was requested but the device reports: $WM_SIZE"
  exit 4
fi

# The AAOS emulator has several displays, so `exec-out screencap` prefixes a warning to the PNG
# on stdout. Capture to a device file and pull it instead.
shot() {
  adb shell screencap -p "/data/local/tmp/$1.png" > /dev/null 2>&1 \
    && adb pull "/data/local/tmp/$1.png" "$OUT/screen-$1.png" > /dev/null 2>&1 || true
}

adb logcat -c || true
adb logcat -v threadtime > "$OUT/logcat.txt" 2>&1 &
LOGCAT_PID=$!

shot before-tests


# One connected run PER CLASS. A comma-separated `class=A,B` filter reached the runner as a single
# class on run 39825471567 (4 tests ran; InputRowLayoutDeviceTest was dropped), so the classes are
# not combined into one filter. Each run's results are copied out before the next overwrites them.
#
# The classes come from the workflow (TEST_CLASSES); each name must be a bare identifier in
# com.aurocopilot.aaos. A class gets at most CLASS_TIMEOUT_S, so one hung suite costs a bounded
# slice of the run instead of the whole job (a timeout is recorded as a failure).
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
  EXTRA=""
  CLASS_TIMEOUT_S=1200
  # The real-model attempt is opt-in by design (RealSlmAttemptDeviceTest's gate); the workflow sets
  # REAL_SLM=1 only on the job that runs a llama-server the emulator can reach at 10.0.2.2:8083.
  if { [ "$CLASS" = "RealSlmAttemptDeviceTest" ] || [ "$CLASS" = "RoutingEvalDeviceTest" ]; } && [ "${REAL_SLM:-0}" = "1" ]; then
    EXTRA="-Pandroid.testInstrumentationRunnerArguments.realSlmAttempt=1"
    # ADR-102: reach the host's llama-server through an adb reverse tunnel on the device's loopback.
    # It does not depend on the emulator's network at all - full run 40354123749 booted with netd
    # failing to install the 10.0.2.2 default route ("Network is unreachable"), and the 10.0.2.2 path
    # below could never come up. The 10.0.2.2 wait stays only as the fallback if the tunnel fails.
    if adb reverse tcp:8083 tcp:8083 >> "$OUT/real-slm-network.txt" 2>&1; then
      adb reverse --list >> "$OUT/real-slm-network.txt" 2>&1
      echo "llama-server tunnelled to the device loopback (adb reverse tcp:8083)" | tee -a "$OUT/real-slm-network.txt"
      EXTRA="$EXTRA -Pandroid.testInstrumentationRunnerArguments.realSlmHost=http://127.0.0.1:8083"
      SLM_ROUTE=loopback
    else
      echo "adb reverse failed - falling back to 10.0.2.2" | tee -a "$OUT/real-slm-network.txt"
      SLM_ROUTE=host
    fi
    # The emulator's network comes up after boot completes; run 39981298693 fired the one attempt
    # while Android's own probes still failed (ECONNREFUSED) and nothing reached llama-server. Wait
    # until the DEVICE can open a socket to the host's server, then let the test make its attempt.
    HAS_NC=$(adb shell "command -v nc > /dev/null && echo yes" | tr -d '\r')
    TOGGLED=no
    for ATTEMPT in $(seq 1 36); do
      [ "$SLM_ROUTE" = "loopback" ] && break
      # Halfway through, re-run the Wi-Fi bring-up once: a failed default-route install does not heal.
      if [ "$ATTEMPT" -eq 18 ] && [ "$TOGGLED" = "no" ]; then
        adb shell svc wifi disable > /dev/null 2>&1; sleep 3; adb shell svc wifi enable > /dev/null 2>&1
        TOGGLED=yes; echo "toggled Wi-Fi to redo the route setup ($(date +%T))" >> "$OUT/real-slm-network.txt"
      fi
      if [ "$HAS_NC" = "yes" ]; then
        PROBE=$(adb shell "nc -w 3 10.0.2.2 8083 < /dev/null > /dev/null 2>&1 && echo REACHABLE")
      else
        # No netcat on the image: wait for Android to report a validated network instead.
        PROBE=$(adb shell dumpsys connectivity | grep -q "VALIDATED" && echo REACHABLE)
      fi
      if echo "$PROBE" | grep -q REACHABLE; then
        echo "llama-server reachable from the emulator at 10.0.2.2:8083" | tee -a "$OUT/real-slm-network.txt"
        break
      fi
      echo "waiting for the emulator network ($(date +%T))" >> "$OUT/real-slm-network.txt"
      sleep 5
    done
  fi
  # ADR-130: the model inside the app, side-loaded as a car would need it. The push and the copy take minutes.
  if [ "$CLASS" = "InProcessModelDeviceTest" ] && [ "${IN_PROCESS_MODEL:-0}" = "1" ]; then
    adb push "$HOME/aaos-eval/gemma-2-2b-it-Q4_K_M.gguf" /data/local/tmp/ 2>&1 | tail -1 | tee -a "$OUT/in-process-model.txt"
    EXTRA="-Pandroid.testInstrumentationRunnerArguments.inProcessModel=1"
    CLASS_TIMEOUT_S=2400
  fi
  # ACR-H6 (ADR-140): whisper.cpp inside the app, hearing the corpus, with the model pushed as a car would receive it.
  if [ "$CLASS" = "InProcessWhisperDeviceTest" ]; then
    adb push "$HOME/aaos-asr/ggml-small-urdu-cs-round4-q5_1.bin" /data/local/tmp/ 2>&1 | tail -1 | tee -a "$OUT/in-process-whisper.txt"
    EXTRA="-Pandroid.testInstrumentationRunnerArguments.inProcessWhisper=1"
    CLASS_TIMEOUT_S=1800
  fi
  # ADR-130 D3: one candidate model inside the app, scored on set 5, on the head unit's plain Android image.
  if [ "$CLASS" = "InProcessModelBenchmarkDeviceTest" ] && [ "${MODEL_BENCH:-0}" = "1" ]; then
    for VALUE in "${MODEL_BENCH_ID:-}" "${MODEL_BENCH_FILE:-}"; do
      case "$VALUE" in
        *[!A-Za-z0-9._-]*|"") echo "::error::Invalid model benchmark value '$VALUE'"; exit 3 ;;
      esac
    done
    # The file sits on /data twice while the test copies it into the app, so show the room there was.
    adb shell df /data 2>&1 | tee -a "$OUT/model-bench.txt"
    adb push "$HOME/aaos-eval/$MODEL_BENCH_FILE" /data/local/tmp/ 2>&1 | tail -1 | tee -a "$OUT/model-bench.txt"
    EXTRA="-Pandroid.testInstrumentationRunnerArguments.modelBench=1"
    EXTRA="$EXTRA -Pandroid.testInstrumentationRunnerArguments.modelBenchFile=$MODEL_BENCH_FILE"
    EXTRA="$EXTRA -Pandroid.testInstrumentationRunnerArguments.modelBenchId=$MODEL_BENCH_ID"
    EXTRA="$EXTRA -Pandroid.testInstrumentationRunnerArguments.modelBenchLayout=${MODEL_BENCH_LAYOUT:-NO_FORMAT}"
    EXTRA="$EXTRA -Pandroid.testInstrumentationRunnerArguments.evalBuild=${GITHUB_SHA:-unrecorded}"
    CLASS_TIMEOUT_S=8580
    ( while sleep 60; do echo "RESOURCES $(date -u +%H:%M) $(free -m | awk '/Mem:/ {print "used=" $3 "MB avail=" $7 "MB"}')"; done ) >> "$OUT/resources.log" 2>&1 &
    BENCH_RESOURCE_WATCH=$!
  fi
  # ADR-129: the routing eval, in the app on the emulator, with the model on the runner through the tunnel above.
  # Its own time budget stops it before this limit, so a slow run still writes its report.
  if [ "$CLASS" = "RoutingEvalDeviceTest" ]; then
    EXTRA="$EXTRA -Pandroid.testInstrumentationRunnerArguments.routingEval=1"
    # In the job log, not a file: a lost runner uploads nothing (run 42639982330).
    free -m || true
    ps -eo rss,comm --sort=-rss | head -6 || true
    EXTRA="$EXTRA -Pandroid.testInstrumentationRunnerArguments.routingEvalNarrow=${ROUTING_EVAL_NARROW:-0}"
    if [ -n "${ROUTING_EVAL_MODEL_ID:-}" ]; then
      EXTRA="$EXTRA -Pandroid.testInstrumentationRunnerArguments.routingEvalModelId=$ROUTING_EVAL_MODEL_ID"
      EXTRA="$EXTRA -Pandroid.testInstrumentationRunnerArguments.routingEvalModelFile=$ROUTING_EVAL_MODEL_FILE"
      EXTRA="$EXTRA -Pandroid.testInstrumentationRunnerArguments.routingEvalModelSize=$ROUTING_EVAL_MODEL_SIZE"
      EXTRA="$EXTRA -Pandroid.testInstrumentationRunnerArguments.routingEvalModelSha=$ROUTING_EVAL_MODEL_SHA"
    fi
    EXTRA="$EXTRA -Pandroid.testInstrumentationRunnerArguments.evalBuild=${GITHUB_SHA:-unrecorded}"
    CLASS_TIMEOUT_S=7500
    # A long job with the emulator, llama-server and Gradle held together: earlier runners were lost to memory
    # with no output, so a repeat leaves evidence (the ai-eval job's watcher, as a file).
    ( while sleep 60; do echo "RESOURCES $(date -u +%H:%M) $(free -m | awk '/Mem:/ {print "used=" $3 "MB avail=" $7 "MB"}')"; done ) >> "$OUT/resources.log" 2>&1 &
    RESOURCE_WATCH=$!
  fi
  rm -rf aaos-shell/build/outputs/androidTest-results/connected aaos-shell/build/reports/androidTests/connected
  # shellcheck disable=SC2086
  timeout "$CLASS_TIMEOUT_S" ./gradlew :aaos-shell:connectedDebugAndroidTest \
    -Pandroid.testInstrumentationRunnerArguments.class=com.aurocopilot.aaos.$CLASS \
    $EXTRA ${GRADLE_PROPS:-} --stacktrace
  CLASS_EXIT=$?
  if [ "$CLASS_EXIT" -eq 124 ]; then echo "::error::$CLASS exceeded ${CLASS_TIMEOUT_S}s"; fi
  if [ "$CLASS_EXIT" -ne 0 ]; then TEST_EXIT=$CLASS_EXIT; fi
  echo "$CLASS: connectedDebugAndroidTest exit code $CLASS_EXIT" | tee -a "$OUT/test-exit-code.txt"
  mkdir -p "$OUT/test-results/$CLASS/report"
  cp -r aaos-shell/build/outputs/androidTest-results/connected/. "$OUT/test-results/$CLASS/" 2>/dev/null || true
  cp -r aaos-shell/build/reports/androidTests/connected/. "$OUT/test-results/$CLASS/report/" 2>/dev/null || true

  if [ "$CLASS" = "DemoVideoDeviceTest" ]; then
    mkdir -p "$OUT/demo"
    adb pull /data/local/tmp/aurocopilot-demo/. "$OUT/demo/" > "$OUT/demo-pull.log" 2>&1 || true
    echo "demo stills pulled: $(ls "$OUT/demo" | grep -c '\.png$')"
  fi

  if [ "$CLASS" = "RoutingEvalDeviceTest" ]; then
    kill "$RESOURCE_WATCH" 2>/dev/null || true
    # Written as the SHELL user for the reason the tour below gives: app-private files are unreachable on AAOS.
    mkdir -p "$OUT/eval"
    adb pull /data/local/tmp/aurocopilot-routing-eval/. "$OUT/eval/" > "$OUT/routing-eval-pull.log" 2>&1 || true
    echo "routing eval reports pulled: $(ls "$OUT/eval" | grep -c '\.json$')"
  fi

  if [ "$CLASS" = "InProcessModelBenchmarkDeviceTest" ] && [ "${MODEL_BENCH:-0}" = "1" ]; then
    kill "$BENCH_RESOURCE_WATCH" 2>/dev/null || true
    mkdir -p "$OUT/eval"
    adb pull /data/local/tmp/aurocopilot-model-bench/. "$OUT/eval/" > "$OUT/model-bench-pull.log" 2>&1 || true
    echo "model benchmark files pulled: $(ls "$OUT/eval" | grep -c '\.json$')"
  fi

  if [ "$CLASS" = "ScreenTourDeviceTest" ]; then
    # The tour captures as the SHELL user into a shell-owned directory (ScreenTourDeviceTest's
    # DEVICE_TOUR_DIR): app-private files were unreachable on AAOS, where apps run as the driver
    # user (runs 39946200055 and 39954702502 pulled 0 of 17).
    mkdir -p "$OUT/tour"
    adb pull /data/local/tmp/aurocopilot-tour/. "$OUT/tour/" > "$OUT/tour-pull.log" 2>&1 || true
    echo "tour screenshots pulled: $(ls "$OUT/tour" | grep -c '\.png$')"
  fi
done

if [ "${RECORD_VIDEO:-false}" = "true" ]; then
  # ADR-102 (suite=demo): DemoVideoDeviceTest records its own walk into the demo directory pulled
  # above (aurocopilot-demo.mp4 beside the stills); this only states what arrived.
  ls -la "$OUT/demo" 2>&1 | tee "$OUT/screenrecord.log"
fi

# Best-effort visual evidence only (not a test): install the debug app and launch it on the AAOS
# display. The connected task uninstalls its APKs when it finishes.
adb install -r aaos-shell/build/outputs/apk/debug/aaos-shell-debug.apk > "$OUT/app-install.txt" 2>&1 || true
adb shell am start -W -n "$APP_ID/.AuroCopilotActivity" > "$OUT/app-launch.txt" 2>&1 || true
sleep 8
shot app-launched

kill "$LOGCAT_PID" 2>/dev/null || true
exit "$TEST_EXIT"
