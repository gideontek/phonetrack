#!/usr/bin/env bash
# The core flow between two real phones and real SIMs: A texts B, B shows A as pending and stays silent, B's owner
# approves, then A gets a location reply (map link, accuracy, mocked coordinates), `last`, `help`, `subscribe` and
# `unsubscribe` all work. B's GPS is mocked at a known point.
set -uo pipefail
source "$(dirname "$0")/lib.sh"
echo "phones/two-way"
phones_begin || exit 1

b_prepare || exit 1
gps_start "$START_LAT" "$START_LON" || exit 1

# 1. A stranger is recorded and not answered.
BASE=$(a_max_id)
a_send "phonetrack"
wait_for 60 bash -c "source '$(dirname "$0")/lib.sh'; prefs_xml | grep -q '$A_TAIL'" \
  && pass "B recorded A's number" || fail "B did not record A's request (prefs: $(prefs_xml | grep -c PENDING) pending)"
assert_contains "$(prefs_xml)" "PENDING" "A is pending"
launch
assert_ui "Needs your decision" "Main shows the request under Needs your decision"
a_assert_silent "$BASE" 15 "B stays silent toward a number that is not approved"

# 2. The owner approves; the next request is answered.
approve_a
ask "phonetrack" "Acc: [0-9]+m" 90 "A gets a location reply with its accuracy"
assert_contains "$A_LAST_REPLY" "openstreetmap.org" "the reply carries the map link"
assert_contains "$A_LAST_REPLY" "37.77" "and B's mocked latitude"
assert_contains "$A_LAST_REPLY" "122.41" "and B's mocked longitude"

# 3. last, help
ask "phonetrack last" "Last known \\(" 60 "last answers from the cached fix"
ask "phonetrack help" "Commands: phonetrack" 60 "help lists the commands"

# 4. subscribe -> confirmation, then a first update; unsubscribe -> cancelled
BASE=$(a_max_id)
a_send "phonetrack subscribe --freq 1 --dist 0 --time 1"
a_wait_reply "$BASE" "Subscribed: update every 1 min" 60 "A gets the subscription confirmation"
a_wait_reply "$BASE" "Acc: [0-9]+m" 90 "and a first location update"
assert_contains "$(prefs_xml)" "subscriptions_list" "B stored the subscription"
assert_contains "$(running_services)" "SubscriptionService" "the subscription service is running on B"
ask "phonetrack unsubscribe" "has been cancelled" 60 "unsubscribe cancels it"
sleep 2
assert_not_contains "$(running_services)" "SubscriptionService" "the service stops with the last subscription"
exit $SCENARIO_FAILED
