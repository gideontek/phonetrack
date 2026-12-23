#!/usr/bin/env bash
# Is this pair of phones fit for the two-phone scenarios? Checks everything the others rely on, so a problem is
# named here instead of showing up as a confusing failure later. Changes nothing lasting.
set -uo pipefail
source "$(dirname "$0")/lib.sh"
echo "phones/preflight  (A=$PHONE_A requester, B=$PHONE_B host)"

[ "$PHONE_A" != "$PHONE_B" ] && pass "two different devices" || { fail "A and B are the same device"; exit 1; }
for d in "$PHONE_A" "$PHONE_B"; do
  [ "$(adb -s "$d" get-state 2>/dev/null)" = device ] && pass "$d is connected and authorised" || { fail "$d is not connected (adb get-state)"; exit 1; }
  sim=$(adb -s "$d" shell getprop gsm.sim.state | tr -d '\r')
  grep -qE "READY|LOADED" <<<"$sim" && pass "$d has a ready SIM ($sim)" || fail "$d has no ready SIM (gsm.sim.state=$sim)"
  api=$(adb -s "$d" shell getprop ro.build.version.sdk | tr -d '\r')
  [ "${api:-0}" -ge 29 ] && pass "$d is API $api (the shell can read the SMS provider)" || fail "$d is API $api: the shell cannot read SMS before API 29"
  adb -s "$d" shell pm list packages | grep -q "package:$PKG\$" && pass "$d has the debug app installed" || fail "$d lacks $PKG (run scripts/run-phones.sh, it installs the build)"
  adb -s "$d" shell pm list packages | grep -q "package:$TEST_PKG\$" && pass "$d has the test APK installed" || fail "$d lacks $TEST_PKG"
done
resolve_numbers && pass "numbers: A=$PHONE_A_NUMBER B=$PHONE_B_NUMBER" || exit 1
[ "$A_TAIL" != "$B_TAIL" ] && pass "the numbers differ" || fail "A and B have the same number"

# A can text. Sent to itself, so no other phone is involved.
adb_a shell pm grant "$TEST_PKG" android.permission.SEND_SMS 2>/dev/null
before=$(a_max_id)
a_send_self() {
  local out
  out=$(adb_a shell "am instrument -w -e phase send-sms -e class com.gideontek.phonetrack.phase.PhoneSenderPhaseTest -e to '$PHONE_A_NUMBER' -e body 'phonetrack preflight' $TEST_PKG/androidx.test.runner.AndroidJUnitRunner" 2>&1)
  grep -q "^OK (1 test)" <<<"$out" && pass "A can send an SMS from its SIM" || { fail "A cannot send an SMS"; echo "$out" | grep -vE '^INSTRUMENTATION_|^$' | head -10 | sed 's/^/        /'; }
}
a_send_self
sleep 3
[ "$(a_max_id)" -gt "$before" ] && pass "A can read the SMS provider as the shell user" || fail "A's SMS provider shows no new row (is another app the default SMS app and not writing it?)"

# B can fake its GPS.
gps_start "$START_LAT" "$START_LON" && pass "B accepts a mock GPS provider" 
out=$("${ADB[@]}" shell dumpsys location 2>/dev/null | grep -iE "gps provider|test provider" -A3 | head -6)
echo "        $(tr '\n' ' ' <<<"$out" | cut -c1-200)"
gps_stop
[ "$(API_LEVEL)" -ge 29 ] && pass "B is API $(API_LEVEL)" || fail "B is too old"
echo "  note  A texts through SmsManager, so this is always plain SMS: the RCS variant of the checklist stays manual"
exit $SCENARIO_FAILED
