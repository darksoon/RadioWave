#!/usr/bin/env bash
# Ends the app in every way a crash report knows and reads what the next start makes of it: the
# release build (R8) for exceptions, native crashes and the question itself, the debug build for
# the unkept foreground promise (exception and "not responding"). Nothing is ever sent.
# Needs an emulator with `adb root` (google_apis image).
# Usage: crash-report-test.sh <app-release.apk> <app-debug.apk> <out-dir>
set -uo pipefail

RELEASE=$1
DEBUG=$2
OUT=$3
P=de.darksoon.radiowave
DIR=/data/data/$P/no_backup/crash
SUMMARY=${GITHUB_STEP_SUMMARY:-/dev/null}
mkdir -p "$OUT"
status=0

adb root >/dev/null 2>&1 || true
sleep 3
adb wait-for-device
adb shell settings put global hide_error_dialogs 1

launch() { adb shell am start -W -n "$P/.MainActivity" >/dev/null 2>&1; }
fresh() { # apk
  adb uninstall "$P" >/dev/null 2>&1 || true
  adb install "$1" >/dev/null || { echo "::error::install failed"; exit 1; }
  adb shell pm grant "$P" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
  launch
  sleep 12
}
pid() { adb shell pidof "$P" | tr -d '\r'; }
wait_for_end() { # pid, seconds
  for _ in $(seq "$2"); do
    [ "$(pid)" != "$1" ] && return 0
    sleep 1
  done
  return 1
}
screen() { # text to look for; prints its centre
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
  adb shell cat /sdcard/ui.xml | python3 -I -c '
import re, sys
for node in re.findall(r"<node [^>]*>", sys.stdin.read()):
    text = re.search(r" text=\"([^\"]*)\"", node)
    if text and text.group(1).startswith(sys.argv[1]):
        x1, y1, x2, y2 = map(int, re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", node).groups())
        print((x1 + x2) // 2, (y1 + y2) // 2)
        break
else:
    sys.exit(1)' "$1"
}
tap() { # text
  local at
  at=$(screen "$1") || { echo "not on the screen: $1"; return 1; }
  # shellcheck disable=SC2086
  adb shell input tap $at
  sleep 3
}

check() { # name, kind, words that must be in the report...
  local name=$1 kind=$2
  shift 2
  launch
  sleep 12
  adb shell "cat $DIR/report-*.json" > "$OUT/crash-$name.json" 2>/dev/null
  local result
  if result=$(python3 -I - "$OUT/crash-$name.json" "$kind" "$@" 2>&1 <<'PY'
import json, re, sys
report = json.load(open(sys.argv[1]))  # fails if there is none or more than one
fields = {"schema", "id", "versionName", "versionCode", "edition", "android", "api", "manufacturer", "model",
          "kind", "hour", "playing", "foreground", "trace", "steps"}
assert set(report) == fields, set(report) ^ fields
assert report["kind"] == sys.argv[2], report["kind"]
assert report["edition"] == "github" and report["versionCode"] > 0
assert all(re.fullmatch(r"-\d{1,6}s [A-Z][A-Z0-9_]{1,39}", s) for s in report["steps"]), report["steps"]
text = "\n".join(report["trace"] + report["steps"])
missing = [word for word in sys.argv[3:] if word not in text]
assert not missing, "missing " + ", ".join(missing)
assert "somafm" not in json.dumps(report)
print("fine")
PY
  ); then result=fine; else status=1; echo "::error::crash report $name: $(tail -1 <<<"$result")"; fi
  echo "crash report $name: $(tail -1 <<<"$result")"
  {
    echo "### Crash report \`$name\` (API ${API_LEVEL:-?}): $(tail -1 <<<"$result")"
    echo '```json'
    head -c 6000 "$OUT/crash-$name.json"
    echo
    echo '```'
  } >> "$SUMMARY"
}
clear_reports() { adb shell "rm -f $DIR/report-*.json"; }

echo "::group::crash reports, release build"
fresh "$RELEASE"
before=$(pid)
adb shell am crash "$P" >/dev/null 2>&1
wait_for_end "$before" 15 || echo "still running"
check exception crash PROCESS_START APP_VISIBLE SCREEN_HOME RemoteServiceException "    at "

# The question: not over the introduction, then with the full text, and "Don't send" deletes.
if screen "RadioWave closed" >/dev/null; then echo "::error::question shown over the introduction"; status=1; fi
if tap Skip && screen "RadioWave closed" >/dev/null; then
  adb exec-out screencap -p > "$OUT/crash-question.png"
  tap "View report"
  adb exec-out screencap -p > "$OUT/crash-text.png"
  screen "This is what" >/dev/null || { echo "::error::full text not shown"; status=1; }
  tap Back
  tap "Don"
  if adb shell "ls $DIR" | grep -q 'report-'; then echo "::error::declined report still there"; status=1; fi
else
  adb exec-out screencap -p > "$OUT/crash-question.png"
  echo "::error::question not shown"
  status=1
fi

clear_reports
before=$(pid)
adb shell kill -11 "$before"
wait_for_end "$before" 30 || echo "still running"
sleep 3
check native native PROCESS_START SIGSEGV "    #00 pc"
echo "::endgroup::"

echo "::group::crash reports, debug build"
broken_promise() { # what follows the start: stop or pause
  adb shell am broadcast -n "$P/.ServiceStartTestReceiver" --es steps "play:good,legacy,$1" \
    --es good "https://ice1.somafm.com/groovesalad-128-mp3" >/dev/null
}
fresh "$DEBUG"
before=$(pid)
broken_promise stop
wait_for_end "$before" 60 || echo "still running"
check promise-stop crash "Service.startForeground()" RadioWaveAutoService STATION_CHANGE ASK_RADIO_SERVICE STOP

clear_reports
before=$(pid)
broken_promise pause
wait_for_end "$before" 90 || echo "still running"
sleep 3
check promise-pause anr STATION_CHANGE PAUSE
echo "::endgroup::"

adb shell settings delete global hide_error_dialogs >/dev/null
exit $status
