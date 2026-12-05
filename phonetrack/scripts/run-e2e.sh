#!/usr/bin/env bash
# One command, one verdict. Runs the unit tests, the instrumented suite and the host scenarios
# on the test emulator, then prints a summary table. Exit code 0 only if everything passed.
#   scripts/run-e2e.sh [--serial emulator-5556] [--api 35] [--fast] [--no-boot] [--skip-unit] [--out DIR]
# Run it from the phonetrack/ directory (the Gradle root).
set -uo pipefail
cd "$(dirname "$0")/.."

SERIAL=""; API=35; FAST=0; BOOT=1; SKIP_UNIT=0; OUT=build/e2e-report
while [ $# -gt 0 ]; do
  case "$1" in
    --serial) SERIAL="$2"; shift 2 ;;
    --api) API="$2"; shift 2 ;;
    --fast) FAST=1; shift ;;
    --no-boot) BOOT=0; shift ;;
    --skip-unit) SKIP_UNIT=1; shift ;;
    --out) OUT="$2"; shift 2 ;;
    *) echo "unknown option $1"; exit 2 ;;
  esac
done

if [ -z "$SERIAL" ]; then
  if [ "$BOOT" = 1 ]; then SERIAL="$(scripts/test-avd.sh start "$API" | tail -1)"; else echo "--no-boot needs --serial"; exit 2; fi
fi
export ANDROID_SERIAL="$SERIAL" SERIAL
echo "Test device: $SERIAL (API $(adb -s "$SERIAL" shell getprop ro.build.version.sdk | tr -d '\r'))"

declare -a NAMES RESULTS
record() { NAMES+=("$1"); RESULTS+=("$2"); }
run() { # run "<name>" <command...>
  local name="$1"; shift
  echo; echo "=== $name"
  if "$@"; then record "$name" PASS; else record "$name" FAIL; fi
}

[ "$SKIP_UNIT" = 1 ] || run "JVM unit tests"            ./gradlew testDebugUnitTest -q
mkdir -p "$OUT"
API_NOW="$(adb -s "$SERIAL" shell getprop ro.build.version.sdk | tr -d '\r')"
PORT="${SERIAL#emulator-}"
restart_emulator() { # a fresh qemu process: a guest reboot keeps the host memory the old one grew to
  scripts/test-avd.sh stop "$PORT"
  scripts/test-avd.sh start "$API_NOW" "$PORT" >/dev/null
  sleep 10
}
RES=app/build/outputs/androidTest-results/connected/debug
rm -rf "$OUT/instrumented" "$OUT/screens"; mkdir -p "$OUT/instrumented" "$OUT/screens"
if [ "$API_NOW" -le 27 ]; then
  # The API 27 image grows to 8-11 GB resident over the whole suite and the host OOM-kills it, so the suite runs in
  # chunks, one test package each, on a fresh emulator process every time.
  # The ui package alone outgrows it (about 9 minutes in), so it is split into groups of classes.
  P=com.gideontek.phonetrack; U=$P.ui
  CHUNKS=(
    "smoke|package=$P.smoke"
    "protocol|package=$P.protocol"
    "notifications|package=$P.notifications"
    "ui-a11y-tour|class=$U.AccessibilityTest,$U.ScreenshotTour"
    "ui-main|class=$U.MainStatusTest,$U.DecisionsTest,$U.SubscriptionsTest,$U.KnownNumbersTest"
    "ui-lock-faq-nav-move|class=$U.LockTest,$U.FaqTest,$U.NavigationTest,$U.MovementSettingsTest"
    "ui-settings-maplink|class=$U.SettingsTest,$U.MapLinkSettingsTest"
    "phase|package=$P.phase"
  )
  chunks_ok=1
  for chunk in "${CHUNKS[@]}"; do
    name="${chunk%%|*}"; arg="${chunk#*|}"
    for attempt in 1 2; do
      echo; echo "=== Instrumented chunk: $name (fresh emulator, attempt $attempt)"
      restart_emulator
      rm -rf "$RES"
      ./gradlew connectedDebugAndroidTest -q "-Pandroid.testInstrumentationRunnerArguments.$arg" 2>&1 | tee "$OUT/chunk.log"
      rc=${PIPESTATUS[0]}
      [ "$rc" = 0 ] && break
      # Retry only when the run itself died (the emulator or instrumentation vanished), never for a failing test.
      grep -q 'Test run failed to complete' "$OUT/chunk.log" || break
    done
    [ "$rc" = 0 ] || chunks_ok=0
    for f in "$RES"/*.xml; do [ -e "$f" ] && cp "$f" "$OUT/instrumented/$name-$(basename "$f")"; done
    [ "$name" = ui-a11y-tour ] && adb -s "$SERIAL" pull /sdcard/phonetrack-screens/. "$OUT/screens" >/dev/null 2>&1
  done
  if [ "$chunks_ok" = 1 ]; then record "Instrumented (all granted)" PASS; else record "Instrumented (all granted)" FAIL; fi
else
  run "Instrumented (all granted)" ./gradlew connectedDebugAndroidTest -q
  # Keep the per-test XML (the release gate reads skips from it) and the UI suite's screenshot tour,
  # which leaves its pictures on the device for a person to look through.
  cp "$RES"/*.xml "$OUT/instrumented/" 2>/dev/null || true
  adb -s "$SERIAL" pull /sdcard/phonetrack-screens/. "$OUT/screens" >/dev/null 2>&1 || true
fi
# Android 8.1 and 10 ask "PhoneTrack is sending a large number of SMS messages" after the instrumented suite's burst
# of replies; the dialog covers the app and fails every UI check in the scenarios. The counter lives in memory,
# so a reboot clears it.
# The emulator is restarted rather than rebooted (see restart_emulator); a cold boot clears the SMS counter too.
if [ "$API_NOW" -le 29 ]; then
  echo; echo "=== Restarting the API $API_NOW emulator (frees its memory, resets the system's outgoing-SMS counter)"
  restart_emulator
fi
for s in scripts/e2e/*.sh; do
  [ "$(basename "$s")" = lib.sh ] && continue
  case "$(basename "$s")" in slow-*) [ "$FAST" = 1 ] && continue ;; esac
  run "Scenario: $(basename "$s" .sh)" bash "$s"
done

echo; echo "================ SUMMARY (device $SERIAL) ================"
status=0
for i in "${!NAMES[@]}"; do
  printf '%-6s %s\n' "${RESULTS[$i]}" "${NAMES[$i]}"
  [ "${RESULTS[$i]}" = PASS ] || status=1
done
for i in "${!NAMES[@]}"; do printf '%s\t%s\n' "${RESULTS[$i]}" "${NAMES[$i]}"; done > "$OUT/summary.txt"
exit $status
