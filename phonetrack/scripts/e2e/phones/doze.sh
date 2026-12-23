#!/usr/bin/env bash
# A subscription keeps delivering while B is unplugged, screen off and forced into Doze. This compresses the
# checklist's 4-hour run into DOZE_MINUTES (default 10); one real overnight run stays on the manual list.
# Changes B's battery and Doze state and resets both on exit. Opt-in: run-phones.sh --doze.
set -uo pipefail
source "$(dirname "$0")/lib.sh"
echo "phones/doze"
phones_begin || exit 1
MINUTES="${DOZE_MINUTES:-10}"

b_prepare || exit 1
gps_start "$START_LAT" "$START_LON" || exit 1
a_send "phonetrack"
wait_for 60 bash -c "source '$(dirname "$0")/lib.sh'; prefs_xml | grep -q '$A_TAIL'" || { fail "B never saw A's request"; exit 1; }
approve_a

BASE=$(a_max_id)
a_send "phonetrack subscribe --freq 1 --dist 0 --time 1"
a_wait_reply "$BASE" "Subscribed" 60 "subscription confirmed"
a_wait_reply "$BASE" "Acc: [0-9]+m" 90 "first update arrives while the screen is on"

"${ADB[@]}" shell dumpsys battery unplug >/dev/null
"${ADB[@]}" shell input keyevent KEYCODE_SLEEP; sleep 2
"${ADB[@]}" shell dumpsys deviceidle enable >/dev/null 2>&1
"${ADB[@]}" shell dumpsys deviceidle force-idle >/dev/null 2>&1
STATE=$("${ADB[@]}" shell dumpsys deviceidle get deep | tr -d '\r')
[ "$STATE" = IDLE ] && pass "B is in deep Doze" || fail "B did not enter deep Doze (deep=$STATE)"

B_BASE=$(sms_max_id)
MARK=$(a_received_since "$BASE" | grep -cE "Acc: [0-9]+m")
echo "  (waiting $MINUTES minutes in Doze, $MARK update(s) so far)"
sleep $((MINUTES * 60))
NOW=$(a_received_since "$BASE" | grep -cE "Acc: [0-9]+m")
# Evidence from B's side, to tell "B did not send" from "A did not receive" and "the mock GPS stopped".
B_SENT=$(sms_rows_since "$B_BASE" | grep -c '^2|.*Acc: [0-9]')
LOOP_ALIVE=$("${ADB[@]}" shell "[ -f $MOCK_DIR/mock_gps.pid ] && kill -0 \$(cat $MOCK_DIR/mock_gps.pid) 2>/dev/null && echo yes || echo no" | tr -d '\r')
echo "  (during Doze: B sent $B_SENT update(s), A received $((NOW - MARK)); mock GPS loop alive: $LOOP_ALIVE; service: $(running_services | grep -c SubscriptionService) line(s))"
GOT=$((NOW - MARK)); NEED=$((MINUTES * 6 / 10))
if [ "$B_SENT" -ge "$NEED" ]; then pass "B sent $B_SENT updates during $MINUTES min of Doze (need $NEED)"; else fail "B sent only $B_SENT updates during $MINUTES min of Doze (need $NEED): the subscription loop stalled"; fi
if [ "$GOT" -ge "$NEED" ]; then pass "A received $GOT of them (need $NEED)"; else fail "A received only $GOT updates (B sent $B_SENT): the texts were lost or delayed after B sent them"; fi
"${ADB[@]}" shell dumpsys deviceidle unforce >/dev/null 2>&1; "${ADB[@]}" shell dumpsys battery reset >/dev/null
"${ADB[@]}" shell input keyevent KEYCODE_WAKEUP
ask "phonetrack unsubscribe" "has been cancelled" 60 "unsubscribe after Doze"
exit $SCENARIO_FAILED
