#!/usr/bin/env bash
# The release checklist's real-phone checks, driven from the host over adb. Needs TWO phones with working SIMs
# (SMS) on USB: A is the requester, B runs PhoneTrack and has its GPS mocked from the host.
#   scripts/run-phones.sh --a <serial> --b <serial> [--a-number +1...] [--b-number +1...]
#                         [--lockscreen] [--doze [--doze-minutes N]] [--upgrade] [--skip-build] [--out DIR]
# Default: preflight, two-way, movement. The opt-in scenarios change something on phone B and put it back:
#   --lockscreen  sets a screen-lock PIN while it runs (secure lock screen notifications)
#   --doze        unplugs the battery in software and forces Doze for N minutes (default 10)
#   --upgrade     UNINSTALLS PhoneTrack on B, installs the previous release tag, then this build over it
# Numbers default to what the SIMs report; many carriers do not expose them, then pass --a-number/--b-number.
# Phone B's PhoneTrack data is wiped by every scenario; keep nothing on it you need. Run from phonetrack/.
set -uo pipefail
cd "$(dirname "$0")/.."

A=""; B=""; ANUM=""; BNUM=""; LOCK=0; DOZE=0; DOZE_MIN=10; UPGRADE=0; BUILD=1; OUT=build/phones-report
while [ $# -gt 0 ]; do
  case "$1" in
    --a) A="$2"; shift 2 ;; --b) B="$2"; shift 2 ;;
    --a-number) ANUM="$2"; shift 2 ;; --b-number) BNUM="$2"; shift 2 ;;
    --lockscreen) LOCK=1; shift ;; --doze) DOZE=1; shift ;; --doze-minutes) DOZE_MIN="$2"; shift 2 ;;
    --upgrade) UPGRADE=1; shift ;; --skip-build) BUILD=0; shift ;; --out) OUT="$2"; shift 2 ;;
    -h|--help) sed -n '2,13p' "$0"; exit 0 ;;
    *) echo "unknown option $1"; exit 2 ;;
  esac
done
if [ -z "$A" ] || [ -z "$B" ]; then
  echo "Pass both phones: --a <serial> --b <serial>. Connected devices:"; adb devices -l | tail -n +2; exit 2
fi
case "$A$B" in *emulator-*) echo "note: an emulator is in the pair; real SIM behaviour is not exercised" ;; esac
export PHONE_A="$A" PHONE_B="$B" PHONE_A_NUMBER="$ANUM" PHONE_B_NUMBER="$BNUM" DOZE_MINUTES="$DOZE_MIN"

if [ "$BUILD" = 1 ]; then
  ./gradlew -q assembleDebug assembleDebugAndroidTest || { echo "build failed"; exit 1; }
fi
APP=app/build/outputs/apk/debug/app-debug.apk
TEST=app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
[ -f "$APP" ] && [ -f "$TEST" ] || { echo "missing APKs: build first (drop --skip-build)"; exit 1; }
for d in "$A" "$B"; do
  echo "Installing on $d"
  out=$(adb -s "$d" install -r -t "$APP" 2>&1) || { echo "$out"
    echo "If this is INSTALL_FAILED_UPDATE_INCOMPATIBLE, a copy with another signature is installed (the F-Droid build?)."
    echo "Uninstalling it deletes its data; do it yourself: adb -s $d uninstall com.gideontek.phonetrack"; exit 1; }
  out=$(adb -s "$d" install -r -t "$TEST" 2>&1) || { echo "$out"; exit 1; }
  adb -s "$d" shell pm grant com.gideontek.phonetrack.test android.permission.SEND_SMS 2>/dev/null
  adb -s "$d" shell svc power stayon true; adb -s "$d" shell settings put global hide_error_dialogs 1
  adb -s "$d" shell input keyevent KEYCODE_WAKEUP
done

mkdir -p "$OUT"; rm -f "$OUT"/*.log
declare -a NAMES RESULTS
run() { # run <name> <script>
  echo; echo "=== $1"
  if bash "scripts/e2e/phones/$2.sh" 2>&1 | tee "$OUT/$2.log"; [ "${PIPESTATUS[0]}" = 0 ]; then NAMES+=("$1"); RESULTS+=(PASS); else NAMES+=("$1"); RESULTS+=(FAIL); fi
}
run "Preflight" preflight
if [ "${RESULTS[0]}" != PASS ]; then
  echo; echo "Preflight failed: fix that first, the other scenarios would only fail in confusing ways."; exit 1
fi
run "Two phones: approve, reply, last, help, subscribe" two-way
run "Movement arrow and distance" movement
[ "$LOCK" = 1 ]    && run "Secure lock screen notifications" lockscreen
[ "$DOZE" = 1 ]    && run "Subscription through Doze ($DOZE_MIN min)" doze
[ "$UPGRADE" = 1 ] && run "Upgrade over the previous release" upgrade

echo; echo "================ SUMMARY (A=$A, B=$B) ================"
status=0
for i in "${!NAMES[@]}"; do printf '%-6s %s\n' "${RESULTS[$i]}" "${NAMES[$i]}"; [ "${RESULTS[$i]}" = PASS ] || status=1; done
for i in "${!NAMES[@]}"; do printf '%s\t%s\n' "${RESULTS[$i]}" "${NAMES[$i]}"; done > "$OUT/summary.txt"
echo "Logs: $OUT/"
echo "Still manual: TalkBack, real GPS outdoors, a real 4 h run, an aggressive-battery OEM phone, RCS contact, F-Droid build."
exit $status
