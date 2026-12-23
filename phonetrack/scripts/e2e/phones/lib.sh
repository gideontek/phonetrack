# Helpers for the two-real-phone scenarios. Source this from a scenario in this folder.
#   PHONE_A  adb serial of the requester (texts the keyword; needs a SIM, no app use)
#   PHONE_B  adb serial of the host (runs PhoneTrack, the phone being tracked)
#   PHONE_A_NUMBER / PHONE_B_NUMBER  the SIM numbers in international form (+1...). Optional: read from the
#                                    phones when they report them, otherwise required.
# Everything in ../lib.sh then targets phone B (SERIAL=B); phone A is reached through the a_* helpers.
: "${PHONE_A:?set PHONE_A to the requester phone's adb serial}"
: "${PHONE_B:?set PHONE_B to the host phone's adb serial}"
export SERIAL="$PHONE_B" ANDROID_SERIAL="$PHONE_B"
source "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"
A_ADB=(adb -s "$PHONE_A")
A_LAST_REPLY=""
TEST_PKG="$PKG.test"
MOCK_DIR=/data/local/tmp
# Fixed start of every scenario: San Francisco, 5 m accuracy.
START_LAT=37.7749; START_LON=-122.4194

adb_a() { "${A_ADB[@]}" "$@"; }

# phone_number <adb-serial>: the SIM's own number, or empty when the phone does not report it
phone_number() {
  local n
  for code in 15 13 17; do
    n=$(adb -s "$1" shell service call iphonesubinfo $code 2>/dev/null | python3 -c '
import re,sys
t=sys.stdin.read()
w=[int(x,16) for x in re.findall(r"\b[0-9a-f]{8}\b", re.sub(r"0x[0-9a-f]{8}:","",t))]
if len(w)<3: sys.exit()
n=w[1]; ch=[]
for x in w[2:]: ch += [x & 0xFFFF, x >> 16]
s="".join(map(chr, ch[:n])) if 0<n<32 else ""
print(s if re.fullmatch(r"\+?[0-9]{7,15}", s) else "")' 2>/dev/null)
    [ -n "$n" ] && { echo "$n"; return; }
  done
}

# digits_tail <number>: the last 9 digits, how the app and these checks compare numbers across formats
digits_tail() { tr -dc '0-9' <<<"$1" | tail -c 9; }

resolve_numbers() {
  PHONE_A_NUMBER="${PHONE_A_NUMBER:-$(phone_number "$PHONE_A")}"
  PHONE_B_NUMBER="${PHONE_B_NUMBER:-$(phone_number "$PHONE_B")}"
  if [ -z "$PHONE_A_NUMBER" ] || [ -z "$PHONE_B_NUMBER" ]; then
    echo "  FAIL  phone numbers unknown (A='${PHONE_A_NUMBER}' B='${PHONE_B_NUMBER}'): export PHONE_A_NUMBER and PHONE_B_NUMBER"
    return 1
  fi
  A_TAIL=$(digits_tail "$PHONE_A_NUMBER"); B_TAIL=$(digits_tail "$PHONE_B_NUMBER")
}

# a_send "<text>": phone A texts <text> to phone B from its real SIM (the test APK's sender)
a_send() {
  local out
  out=$(adb_a shell "am instrument -w -e phase send-sms -e class com.gideontek.phonetrack.phase.PhoneSenderPhaseTest -e to '$PHONE_B_NUMBER' -e body '$1' $TEST_PKG/androidx.test.runner.AndroidJUnitRunner" 2>&1)
  if grep -q "^OK (1 test)" <<<"$out"; then pass "A sent: $1"; else fail "A could not send \"$1\""; echo "$out" | grep -vE '^INSTRUMENTATION_|^$' | head -15 | sed 's/^/        /'; fi
}

# a_max_id / a_rows_since <id>: what phone A received ("type|address|body", type 1 = received), newest first.
# The provider keeps rows between runs, so every scenario takes a baseline first.
a_max_id() {
  adb_a shell "content query --uri content://sms --projection _id --sort '_id DESC'" 2>/dev/null | head -1 | sed -E 's/.*_id=([0-9]+).*/\1/' | grep -E '^[0-9]+$' || echo 0
}
a_rows_since() {
  adb_a shell "content query --uri content://sms --projection _id,type,address,body --where '_id>$1' --sort '_id DESC'" 2>/dev/null \
    | sed -E 's/^Row: [0-9]+ _id=[0-9]+, type=([0-9]+), address=([^,]*), body=/\1|\2|/'
}
# a_received_since <id>: the bodies A received from B since the baseline, whole messages joined on one line each
a_received_since() { a_rows_since "$1" | python3 -c '
import sys,re
rows=[]; cur=None
for line in sys.stdin.read().splitlines():
    m=re.match(r"^(\d)\|([^|]*)\|(.*)$", line)
    if m:
        cur=[m.group(1), m.group(2), m.group(3)]; rows.append(cur)
    elif cur is not None: cur[2]+=" / "+line
for t,a,b in rows:
    if t=="1": print(a+"|"+b)'; }

# a_wait_reply <baseline> <regex> <timeout_s> <description>: A receives a message from B matching the regex
a_wait_reply() {
  local base="$1" re="$2" t="$3" what="$4" got=""
  local end=$((SECONDS + t))
  while [ $SECONDS -lt $end ]; do
    got=$(a_received_since "$base" | grep -F "$B_TAIL" | grep -E -- "$re")
    [ -n "$got" ] && { pass "$what"; A_LAST_REPLY="$got"; return 0; }
    sleep 3
  done
  fail "$what (no matching message in ${t}s; A received: $(a_received_since "$base" | head -3 | tr '\n' ';'))"
  return 1
}
# a_assert_silent <baseline> <seconds> <description>: nothing from B reaches A
a_assert_silent() {
  sleep "$2"
  local got; got=$(a_received_since "$1" | grep -F "$B_TAIL" | grep -F "[PhoneTrack]")
  if [ -z "$got" ]; then pass "$3"; else fail "$3 (A received: $got)"; fi
}

# ---- mock GPS on phone B ---------------------------------------------------------------------
# `cmd location providers` test commands put a fake GPS provider in place of the real one; a loop running on the
# phone re-reports the position from a file every second (a one-shot request only sees fixes reported after it
# registers). The position changes by writing the file: gps_set <lat> <lon>.
gps_start() { # <lat> <lon> [accuracy_m]
  gps_stop >/dev/null 2>&1
  local acc="${3:-5}"
  "${ADB[@]}" shell "cmd location set-location-enabled true; settings put secure location_mode 3" >/dev/null 2>&1
  # The shell needs the mock-location app op before it may add a test provider.
  "${ADB[@]}" shell "appops set com.android.shell android:mock_location allow" >/dev/null 2>&1
  "${ADB[@]}" shell "cmd location providers add-test-provider gps --supportsAltitude --supportsSpeed --supportsBearing --powerRequirement 1" >/dev/null 2>&1
  "${ADB[@]}" shell "cmd location providers set-test-provider-enabled gps true" >/dev/null 2>&1
  gps_set "$1" "$2"
  "${ADB[@]}" shell "cat > $MOCK_DIR/mock_gps.sh" <<LOOP
#!/system/bin/sh
echo \$\$ > $MOCK_DIR/mock_gps.pid
while :; do
  read lat lon < $MOCK_DIR/mock_gps.pos
  cmd location providers set-test-provider-location gps --location "\$lat,\$lon" --accuracy $acc >/dev/null 2>&1
  sleep 1
done
LOOP
  "${ADB[@]}" shell "chmod 755 $MOCK_DIR/mock_gps.sh; nohup sh $MOCK_DIR/mock_gps.sh >/dev/null 2>&1 &"
  sleep 3
  if "${ADB[@]}" shell dumpsys location 2>/dev/null | grep -q "gps provider \[mock\]"; then
    pass "mock GPS running at $1,$2"
  else
    fail "mock GPS could not be started on phone B (cmd location providers add-test-provider)"; return 1
  fi
}
gps_set() { "${ADB[@]}" shell "echo '$1 $2' > $MOCK_DIR/mock_gps.pos"; }
gps_stop() {
  "${ADB[@]}" shell "[ -f $MOCK_DIR/mock_gps.pid ] && kill \$(cat $MOCK_DIR/mock_gps.pid) 2>/dev/null; rm -f $MOCK_DIR/mock_gps.pid $MOCK_DIR/mock_gps.sh $MOCK_DIR/mock_gps.pos; cmd location providers remove-test-provider gps" >/dev/null 2>&1
}
# gps_offset_north <metres>: latitude after moving that far north of the start (1 degree = 111,320 m)
gps_north() { python3 -c "print(round($START_LAT + $1/111320.0, 6))"; }

# b_prepare: phone B ready to be tracked: app data wiped and permissions granted, listening on, GPS mocked
b_prepare() { # [extra seed_prefs args...]
  clean_start
  seed_prefs "sms_enabled=b:true" "prefs_schema_version=i:2" "$@"
  "${ADB[@]}" shell dumpsys deviceidle whitelist +"$PKG" >/dev/null 2>&1 || true   # as a user who excluded the app from battery optimisation
  launch || { fail "the app did not come up on phone B"; return 1; }
}

# approve_a: approve A's pending request on B (tap Approve, as the owner would)
approve_a() {
  launch || { fail "the app is not in front on phone B"; return 1; }   # also wakes a sleeping phone
  assert_ui "Needs your decision" "B shows the pending request" 30
  tap_text "Approve"; sleep 2
  if prefs_xml | grep -q 'APPROVED'; then pass "B's owner approved A"; else fail "approval was not stored on B"; fi
}

# send_and_wait <text> <regex> <timeout> <description>: A texts, then B's reply must show up on A
ask() {
  local base; base=$(a_max_id)
  a_send "$1"
  a_wait_reply "$base" "$2" "$3" "$4"
}

# cleanup that every phone scenario installs: the mock provider, battery and Doze overrides, the lock
phones_cleanup() {
  gps_stop >/dev/null 2>&1
  "${ADB[@]}" shell "dumpsys deviceidle unforce; dumpsys battery reset" >/dev/null 2>&1
}
# phones_begin: every scenario calls this once after sourcing. The cleanup trap lives here and not at the top level of
# this file because scenarios poll with `bash -c "source lib.sh; ..."`, and each of those polls would run the cleanup
# (removing the mock GPS) when it exits.
phones_begin() { resolve_numbers || return 1; trap phones_cleanup EXIT; }
