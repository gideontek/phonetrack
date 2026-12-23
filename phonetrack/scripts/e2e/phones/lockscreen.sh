#!/usr/bin/env bash
# The owner notification on a phone with a secure lock screen and "hide sensitive content" on: a request from a new
# number shows only "New location request", with no number and no buttons, until the phone is unlocked; then the full
# text and the Approve buttons appear.
# INVASIVE: sets a screen-lock PIN on phone B (and removes it again, also on failure). Opt-in: run-phones.sh --lockscreen.
# If a run is killed hard, remove the PIN with:  adb -s <B> shell locksettings clear --old 2468
set -uo pipefail
source "$(dirname "$0")/lib.sh"
echo "phones/lockscreen"
phones_begin || exit 1
PIN=2468
PRIV=$("${ADB[@]}" shell settings get secure lock_screen_allow_private_notifications | tr -d '\r')
SHOW=$("${ADB[@]}" shell settings get secure lock_screen_show_notifications | tr -d '\r')
unlock_cleanup() {
  "${ADB[@]}" shell "locksettings clear --old $PIN" >/dev/null 2>&1
  for kv in "lock_screen_allow_private_notifications:$PRIV" "lock_screen_show_notifications:$SHOW"; do
    k=${kv%%:*}; v=${kv#*:}
    if [ "$v" = null ] || [ -z "$v" ]; then "${ADB[@]}" shell settings delete secure "$k" >/dev/null 2>&1; else "${ADB[@]}" shell settings put secure "$k" "$v" >/dev/null 2>&1; fi
  done
  phones_cleanup
}
trap unlock_cleanup EXIT

b_prepare || exit 1
gps_start "$START_LAT" "$START_LON" || exit 1

"${ADB[@]}" shell "locksettings set-pin $PIN" >/dev/null 2>&1
"${ADB[@]}" shell "locksettings get-disabled" >/dev/null 2>&1
if "${ADB[@]}" shell "locksettings verify --old $PIN" 2>&1 | grep -qi "verified successfully"; then pass "B has a PIN lock"; else fail "could not set a PIN on B (an existing lock? remove it first)"; exit 1; fi
"${ADB[@]}" shell settings put secure lock_screen_show_notifications 1
"${ADB[@]}" shell settings put secure lock_screen_allow_private_notifications "${LOCKSCREEN_CONTROL:-0}"   # 0 = hide sensitive content (LOCKSCREEN_CONTROL=1 shows it: the checks below must then FAIL, a negative control)
"${ADB[@]}" shell input keyevent KEYCODE_HOME; "${ADB[@]}" shell input keyevent KEYCODE_SLEEP; sleep 2

a_send "phonetrack"
wait_for 60 bash -c "source '$(dirname "$0")/lib.sh'; prefs_xml | grep -q '$A_TAIL'" && pass "B recorded the request" || fail "B did not record the request"
sleep 3

# locked: read what the shade shows on the keyguard
"${ADB[@]}" shell input keyevent KEYCODE_WAKEUP; sleep 2
"${ADB[@]}" shell cmd statusbar expand-notifications; sleep 2
LOCKED=$(ui_text)
if grep -q "New location request" <<<"$LOCKED"; then pass "locked: the public notification says New location request"; else fail "locked: no 'New location request' on the lock screen"; echo "$LOCKED" | head -12 | sed 's/^/        ui: /'; fi
assert_not_contains "$LOCKED" "$A_TAIL" "locked: A's number is not shown"
assert_not_contains "$LOCKED" "Approve" "locked: no Approve button"
assert_not_contains "$LOCKED" "Block" "locked: no Block button"

# unlocked
"${ADB[@]}" shell input keyevent KEYCODE_MENU 2>/dev/null
"${ADB[@]}" shell input swipe 540 1800 540 600 300; sleep 1
"${ADB[@]}" shell input text "$PIN"; "${ADB[@]}" shell input keyevent KEYCODE_ENTER; sleep 3
"${ADB[@]}" shell cmd statusbar expand-notifications; sleep 2
OPEN=$(ui_text)
if grep -q "$A_TAIL" <<<"$OPEN"; then pass "unlocked: the notification names the number"; else fail "unlocked: the number is not in the notification"; echo "$OPEN" | head -12 | sed 's/^/        ui: /'; fi
assert_contains "$OPEN" "Block" "unlocked: Block button"
assert_contains "$OPEN" "Approve" "unlocked: Approve button"
exit $SCENARIO_FAILED
