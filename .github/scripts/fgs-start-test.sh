#!/usr/bin/env bash
# Starts the radio from the background long after a pause (widget button, radio alarm) and checks
# that the playback service stays in the foreground the whole time (ForegroundStartGuard).
# Needs a debuggable APK and an emulator with `adb root` (google_apis image). Media3 keeps the
# foreground for ten minutes after a pause; a debug property shortens that to seconds.
# Usage: fgs-start-test.sh <app-debug.apk> <out-dir>
set -uo pipefail

APK=$1
OUT=$2
P=de.darksoon.radiowave
S=$P/$P.auto.RadioWaveAutoService
# A stream that sends song titles.
STREAM=${FGS_STREAM:-https://ice1.somafm.com/groovesalad-128-mp3}
GRACE_MS=10000
WAIT_S=${FGS_WAIT_S:-75}
SUMMARY=${GITHUB_STEP_SUMMARY:-/dev/null}
mkdir -p "$OUT"
status=0

adb root >/dev/null 2>&1 || true
sleep 3
adb wait-for-device

start() { # action, more extras
  local action=$1
  shift
  adb shell am start-foreground-service -n "$S" -a "$P.action.$action" --es "$P.extra.WIDGET_TOKEN" "$TOKEN" "$@" >/dev/null
}
session_state() {
  adb shell dumpsys media_session | grep -A40 "$P" | grep -oE 'state=(PLAYING|PAUSED|BUFFERING|STOPPED|NONE|ERROR)' | head -1
}
wait_for_state() { # state, seconds
  for _ in $(seq "$2"); do
    [ "$(session_state)" = "state=$1" ] && return 0
    sleep 1
  done
  return 1
}

run_case() { # name, guard on|off, trigger command...
  local name=$1 guard=$2
  shift 2
  local file="$OUT/fgs-$name.txt" result
  echo "::group::foreground start $name"
  adb uninstall "$P" >/dev/null 2>&1 || true
  adb install "$APK" >/dev/null || { echo "::error::install of the debug app failed"; status=1; return; }
  adb shell pm grant "$P" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
  adb shell setprop debug.radiowave.fgs_timeout_ms "$GRACE_MS"
  adb shell setprop debug.radiowave.fgs_guard "$guard"
  adb shell am start -W -n "$P/.MainActivity" >/dev/null 2>&1
  sleep 10
  # The first request, with a wrong token, only creates this install's token.
  TOKEN=x
  start WIDGET_RESUME
  sleep 4
  TOKEN=$(adb shell cat "/data/data/$P/shared_prefs/widget_intents.xml" | sed -n 's/.*name="token">\([^<]*\)<.*/\1/p')
  start PLAY_STATION --es "$P.extra.STATION_UUID" fgs-test \
    --es "$P.extra.STATION_NAME" Groove --es "$P.extra.STREAM_URL" "$STREAM"
  if [ -z "$TOKEN" ] || ! wait_for_state PLAYING 40; then
    result="NOT CHECKED (the station did not play: $(session_state))"
  else
    sleep 20
    adb shell cmd media_session dispatch pause
    adb shell input keyevent HOME
    sleep "$WAIT_S"
    if adb shell dumpsys activity services "$S" | grep -q 'isForeground=true'; then
      result="NOT CHECKED (still in the foreground after the pause)"
    else
      local since
      since=$(adb shell date "+%m-%d_%H:%M:%S.000" | tr -d '\r' | tr _ ' ')
      "$@"
      sleep 25
      {
        echo "--- foreground events of the playback service"
        adb logcat -b events -d -T "$since" | grep -E 'am_foreground_service_(start|stop|denied)' | grep RadioWaveAutoService
        echo "--- who updated the notification"
        adb logcat -d -T "$since" -s RadioWaveFgs:I
        echo "--- end"
        adb shell dumpsys activity services "$S" | grep -E 'isForeground|startForegroundCount'
        session_state
      } > "$file" 2>&1
      if ! grep -q 'am_foreground_service_start' "$file"; then
        result="NOT CHECKED (no foreground start seen)"
      elif grep -qE 'am_foreground_service_(stop|denied)' "$file"; then
        result="LEFT THE FOREGROUND"
      elif grep -q 'isForeground=true' "$file" && grep -q 'state=PLAYING' "$file"; then
        result="stayed in the foreground"
      else
        result="NOT PLAYING IN THE FOREGROUND"
      fi
    fi
  fi
  case "$guard:$result" in
    on:stayed*) ;;
    on:"NOT CHECKED"*) echo "::warning::foreground start $name: $result" ;;
    on:*) echo "::error::foreground start $name: $result"; status=1 ;;
    # The counter-check only shows that this test can see the failure at all.
    off:LEFT*) result="$result (expected, guard off)" ;;
    off:*) echo "::warning::counter-check without guard did not fail: $result" ;;
  esac
  echo "foreground start $name: $result"
  [ -f "$file" ] && cut -c1-600 "$file" | head -60
  {
    echo "### Foreground start \`$name\` (API ${API_LEVEL:-?}): $result"
    if [ -f "$file" ]; then
      echo '```'
      cut -c1-400 "$file" | head -40
      echo '```'
    fi
  } >> "$SUMMARY"
  echo "::endgroup::"
}

run_case widget on start WIDGET_RESUME
run_case alarm on start ALARM --ez "$P.extra.ALARM_SNOOZE" true
run_case widget-without-guard off start WIDGET_RESUME

adb shell setprop debug.radiowave.fgs_timeout_ms '""'
adb shell setprop debug.radiowave.fgs_guard '""'
exit $status
