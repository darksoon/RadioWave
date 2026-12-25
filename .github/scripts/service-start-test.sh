#!/usr/bin/env bash
# Starts stations inside the app and pauses, stops or switches at once, with dead streams, without
# network and during a phone call. None of that may end in "Context.startForegroundService() did
# not then call Service.startForeground()", and no foreground service may be left behind.
# Needs the debug APK (ServiceStartTestReceiver).
# Usage: service-start-test.sh <app-debug.apk> <out-dir>
set -uo pipefail

APK=$1
OUT=$2
P=de.darksoon.radiowave
S=$P/$P.auto.RadioWaveAutoService
GOOD=${FGS_STREAM:-https://ice1.somafm.com/groovesalad-128-mp3}
OTHER=https://ice1.somafm.com/dronezone-128-mp3
REFUSED=http://127.0.0.1:9/live
DEAD=http://10.255.255.1:8000/live
# How long after an unkept promise Android reports it: 40 s on the emulators with API 34 and 36,
# sometimes a little more. The counter-check has to fail within this time as well.
WATCH_S=60
SUMMARY=${GITHUB_STEP_SUMMARY:-/dev/null}
FAILURE='did not then call Service.startForeground|ForegroundServiceDidNotStartInTime|Bringing down service while still waiting for start foreground'
mkdir -p "$OUT"
status=0

adb root >/dev/null 2>&1 || true
sleep 3
adb wait-for-device
adb uninstall "$P" >/dev/null 2>&1 || true
adb install "$APK" >/dev/null || { echo "::error::install of the debug app failed"; exit 1; }
adb shell pm grant "$P" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
# Media3 keeps the foreground for ten minutes after a pause; here only for seconds.
adb shell setprop debug.radiowave.fgs_timeout_ms 5000

steps() {
  adb shell am broadcast -n "$P/.ServiceStartTestReceiver" --es steps "$1" \
    --es good "$GOOD" --es other "$OTHER" --es refused "$REFUSED" --es dead "$DEAD" --es invalid not-an-address >/dev/null
}

run_case() { # name, ok|fails, idle|any (foreground at the end), command...
  local name=$1 expect=$2 at_end=$3
  shift 3
  local file="$OUT/service-start-$name.txt" since pid_before pid_after result
  echo "::group::service start $name"
  adb shell am force-stop "$P"
  adb shell am start -W -n "$P/.MainActivity" >/dev/null 2>&1
  sleep 8
  pid_before=$(adb shell pidof "$P" | tr -d '\r')
  since=$(adb shell date "+%m-%d_%H:%M:%S.000" | tr -d '\r' | tr _ ' ')
  "$@"
  sleep "$WATCH_S"
  pid_after=$(adb shell pidof "$P" | tr -d '\r')
  {
    echo "pid before=$pid_before after=$pid_after"
    adb logcat -b all -d -T "$since" | grep -E "$FAILURE|ServiceStartTest|am_foreground_service|am_crash|am_anr|FATAL EXCEPTION|Playback service not started" | cut -c1-260
    adb shell dumpsys activity services "$S" | grep -E 'isForeground|startRequested' | cut -c1-120
  } > "$file" 2>&1
  if ! grep -q 'ServiceStartTest: steps done' "$file" && [ "$name" != foreign-start ] && [ "$expect" = ok ]; then
    result="NOT CHECKED (steps did not run)"
  elif grep -qE "$FAILURE" "$file"; then
    result="KILLED BY ANDROID"
  elif [ -z "$pid_before" ] || [ "$pid_before" != "$pid_after" ]; then
    result="PROCESS GONE"
  elif [ "$at_end" = idle ] && grep -q 'isForeground=true' "$file"; then
    result="FOREGROUND SERVICE LEFT BEHIND"
  else
    result="fine"
  fi
  case "$expect:$result" in
    ok:fine) ;;
    ok:*) echo "::error::service start $name: $result"; status=1 ;;
    fails:KILLED*) result="$result (expected, start as up to 1.0.24)" ;;
    fails:*) echo "::warning::counter-check $name did not fail: $result" ;;
  esac
  echo "service start $name: $result"
  head -40 "$file"
  {
    echo "### Service start \`$name\` (API ${API_LEVEL:-?}): $result"
    echo '```'
    head -20 "$file"
    echo '```'
  } >> "$SUMMARY"
  echo "::endgroup::"
}

# Every stop ends the service, so an unkept promise shows at once and not only at the end.
quick_taps() {
  local list=""
  for ms in 0 50 100 200 300; do
    list="$list,play:good,wait:$ms,pause,wait:700,stop,wait:700"
    list="$list,play:good,wait:$ms,stop,wait:700"
  done
  steps "${list#,},play:good,wait:0,pause"
}
quick_switch() {
  local round="play:good,wait:100,play:other,wait:50,play:good,play:other,wait:300"
  steps "$round,stop,wait:500,$round,pause,wait:500,stop,wait:500,$round,pause"
}
bad_streams() {
  steps "play:refused,wait:1500,stop,wait:500,play:invalid,wait:1500,stop,wait:500,play:dead,wait:1500,stop,wait:500,play:refused,wait:50,pause,wait:500,stop,wait:500,play:invalid"
}
airplane() {
  adb shell cmd connectivity airplane-mode enable >/dev/null 2>&1
  sleep 4
  steps "play:good,wait:1500,stop,wait:500,play:good,wait:100,pause,wait:500,stop,wait:500,play:good"
}
phone_call() {
  adb emu gsm call 5551234 >/dev/null 2>&1
  sleep 3
  adb emu gsm accept 5551234 >/dev/null 2>&1
  sleep 3
  steps "play:good"
}
foreign_start() {
  adb shell am start-foreground-service -n "$S" -a some.other.app.ACTION >/dev/null
}
legacy() {
  steps "play:good,legacy,$1"
}

run_case quick-taps ok idle quick_taps
run_case quick-switch ok idle quick_switch
run_case bad-streams ok any bad_streams
run_case airplane ok any airplane
adb shell cmd connectivity airplane-mode disable >/dev/null 2>&1
sleep 8
run_case phone-call ok any phone_call
adb emu gsm cancel 5551234 >/dev/null 2>&1
sleep 3
run_case foreign-start ok idle foreign_start
run_case counter-check-pause fails any legacy pause
run_case counter-check-stop fails any legacy stop

adb shell setprop debug.radiowave.fgs_timeout_ms '""'
exit $status
