#!/usr/bin/env bash
# Runs the Android Auto browse test (autotest/src/androidTest/.../AutoBrowseTest.kt) against a
# freshly installed RadioWave in several network scenarios and collects logcat, crashes and ANRs.
# Usage: auto-browse-test.sh <app.apk> <client.apk> <client-test.apk> <out-dir> [mapping.txt]
set -uo pipefail

APP_APK=$1
CLIENT_APK=$2
TEST_APK=$3
OUT=$4
MAPPING=${5:-}
PKG=de.darksoon.radiowave
RUNNER=de.darksoon.radiowave.autotest.test/androidx.test.runner.AndroidJUnitRunner
SUMMARY=${GITHUB_STEP_SUMMARY:-/dev/null}
mkdir -p "$OUT"
status=0

adb wait-for-device
adb logcat -G 16M >/dev/null 2>&1 || true
adb shell settings put global package_verifier_user_consent -1 >/dev/null 2>&1 || true
adb uninstall "$PKG" >/dev/null 2>&1 || true
adb install "$APP_APK" || { echo "::error::install of RadioWave failed"; exit 1; }
adb install -r "$CLIENT_APK" || exit 1
adb install -r "$TEST_APK" || exit 1

network() {
  local state=$1
  if [ "$state" = off ]; then
    adb shell cmd connectivity airplane-mode enable >/dev/null 2>&1 || true
    adb shell svc wifi disable >/dev/null 2>&1 || true
    adb shell svc data disable >/dev/null 2>&1 || true
  else
    adb shell cmd connectivity airplane-mode disable >/dev/null 2>&1 || true
    adb shell svc wifi enable >/dev/null 2>&1 || true
    adb shell svc data enable >/dev/null 2>&1 || true
    adb emu network delay none >/dev/null 2>&1 || true
    adb emu network speed full >/dev/null 2>&1 || true
  fi
  sleep 8
  adb shell ping -c 1 -W 3 8.8.8.8 >/dev/null 2>&1 && echo "network: online" || echo "network: offline"
}

run_scenario() {
  local name=$1 expect=$2
  echo "::group::scenario $name"
  # Fresh state like a first install: no favorites, no last station, no podcasts.
  adb shell pm clear "$PKG" >/dev/null
  adb logcat -c || true
  adb shell am instrument -w -r \
    -e scenario "$name" -e expectNetwork "$expect" \
    -e class de.darksoon.radiowave.autotest.AutoBrowseTest \
    "$RUNNER" > "$OUT/$name-instrument.txt" 2>&1
  sleep 2
  adb logcat -d -v threadtime > "$OUT/$name-logcat.txt" || true
  if [ -n "$MAPPING" ] && [ -f "$MAPPING" ]; then
    RETRACE=$(ls "${ANDROID_HOME:-/usr/local/lib/android/sdk}"/cmdline-tools/*/bin/retrace 2>/dev/null | head -1)
    if [ -n "$RETRACE" ]; then
      "$RETRACE" "$MAPPING" "$OUT/$name-logcat.txt" > "$OUT/$name-logcat-retraced.txt" 2>/dev/null || true
    fi
  fi
  local log="$OUT/$name-logcat.txt"
  [ -s "$OUT/$name-logcat-retraced.txt" ] && log="$OUT/$name-logcat-retraced.txt"

  local crashes anrs fgs
  crashes=$(grep -c "Process: $PKG" "$log" || true)
  anrs=$(grep -c "ANR in $PKG" "$log" || true)
  fgs=$(grep -c "did not then call Service.startForeground\|ForegroundServiceDidNotStartInTime" "$log" || true)
  local result="passed"
  if ! grep -q "^OK (" "$OUT/$name-instrument.txt"; then result="FAILED"; status=1; fi
  if [ "$crashes" != 0 ] || [ "$anrs" != 0 ] || [ "$fgs" != 0 ]; then result="FAILED"; status=1; fi

  {
    echo "### Scenario \`$name\` (API ${API_LEVEL:-?}): $result"
    echo "crashes: $crashes, ANRs: $anrs, foreground-service timeouts: $fgs"
    echo '```'
    grep -E "AutoBrowseTest" "$log" | grep -E "FAIL|connect|children '|search|playback|state=|scenario=|NOTE" | sed -E 's/^.*AutoBrowseTest: //' | head -120
    echo '```'
    if [ "$crashes" != 0 ] || [ "$anrs" != 0 ] || [ "$fgs" != 0 ]; then
      echo '```'
      grep -n -A 40 "FATAL EXCEPTION\|ANR in $PKG\|did not then call Service.startForeground" "$log" | head -150
      echo '```'
    fi
  } >> "$SUMMARY"
  sed -n '1,400p' "$OUT/$name-instrument.txt" | tail -40
  grep -n -A 40 "FATAL EXCEPTION\|ANR in $PKG" "$log" | head -120 || true
  echo "scenario $name: $result (crashes=$crashes anrs=$anrs fgs=$fgs)"
  echo "::endgroup::"
}

network on
run_scenario online true

# Slow mobile network: content must still load in time (or show a readable message).
adb emu network delay gprs >/dev/null 2>&1 || true
adb emu network speed gsm >/dev/null 2>&1 || true
run_scenario slow false
network on

network off
run_scenario offline false
network on

exit $status
