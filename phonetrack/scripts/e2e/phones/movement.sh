#!/usr/bin/env bash
# A walks nowhere, B does: a 1-minute subscription, B's mocked GPS moves 400 m north between two updates, and the
# second update reports the direction and distance. Compass letters are used (plain ASCII, readable from the SMS
# provider on any phone). Takes about 4 minutes.
set -uo pipefail
source "$(dirname "$0")/lib.sh"
echo "phones/movement"
phones_begin || exit 1

b_prepare "reply_move_cardinal=b:true" "reply_move_show=b:true" || exit 1
gps_start "$START_LAT" "$START_LON" || exit 1
# A is approved from the start so the scenario tests movement, not the approval flow (two-way covers that).
a_send "phonetrack"
wait_for 60 bash -c "source '$(dirname "$0")/lib.sh'; prefs_xml | grep -q '$A_TAIL'" || { fail "B never saw A's request"; exit 1; }
approve_a

BASE=$(a_max_id)
a_send "phonetrack subscribe --freq 1 --dist 0 --time 1"
a_wait_reply "$BASE" "Subscribed" 60 "subscription confirmed"
a_wait_reply "$BASE" "Acc: [0-9]+m" 90 "first update"
FIRST=$(a_received_since "$BASE" | grep -cE "Acc: [0-9]+m")
assert_not_contains "$A_LAST_REPLY" " N4" "the first update has no movement yet"

gps_set "$(gps_north 400)" "$START_LON"
echo "  (B moved 400 m north; waiting for the next update)"
end=$((SECONDS + 150)); MOVED=""
while [ $SECONDS -lt $end ]; do
  MOVED=$(a_received_since "$BASE" | grep -E "Acc: [0-9]+m" | grep -E "(^|[^A-Za-z])N[EW]?[0-9]{3}m")
  [ -n "$MOVED" ] && break; sleep 5
done
if [ -n "$MOVED" ]; then pass "an update reports the move north: $(head -1 <<<"$MOVED" | grep -oE 'N[EW]?[0-9]+m')"; else fail "no update reported the 400 m move (A received $(a_received_since "$BASE" | head -3 | tr '\n' ';'))"; fi
D=$(grep -oE "N[EW]?[0-9]+" <<<"$MOVED" | head -1 | grep -oE "[0-9]+")
if [ -n "$D" ] && [ "$D" -ge 350 ] && [ "$D" -le 450 ]; then pass "the distance is about 400 m ($D m)"; else fail "the distance is not about 400 m (${D:-none})"; fi
ask "phonetrack unsubscribe" "has been cancelled" 60 "unsubscribe"
exit $SCENARIO_FAILED
