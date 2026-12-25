#!/usr/bin/env bash
# Rewinding the live stream with the real player on an emulator: position, titles, one connection,
# network loss while listening further back, pause, and that no audio is left on the phone.
# The sound itself is not checked. Needs the debug APK (ServiceStartTestReceiver) and adb root.
# Usage: rewind-test.sh <app-debug.apk> <out-dir>
set -uo pipefail

APK=$1
OUT=$2
P=de.darksoon.radiowave
PORT=8765
HOST=http://10.0.2.2:$PORT
SUMMARY=${GITHUB_STEP_SUMMARY:-/dev/null}
HERE=$(dirname "$0")
mkdir -p "$OUT"
LOG=$OUT/rewind.txt
: > "$LOG"
status=0

adb root >/dev/null 2>&1 || true
sleep 3
adb wait-for-device
adb uninstall "$P" >/dev/null 2>&1 || true
# The other tests crash the app on purpose.
adb logcat -b crash -c
adb install "$APK" >/dev/null || { echo "::error::install of the debug app failed"; exit 1; }
adb shell pm grant "$P" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true

# A tone: the app takes digital silence for a dead stream.
command -v ffmpeg >/dev/null || sudo apt-get install -y -qq ffmpeg >/dev/null 2>&1 || { sudo apt-get update -qq; sudo apt-get install -y -qq ffmpeg; } >/dev/null 2>&1
ffmpeg -v error -y -f lavfi -i "sine=frequency=330:beep_factor=3:duration=60" -ac 2 -ar 44100 -b:a 128k -write_xing 0 "$OUT/recording.mp3"
python3 "$HERE/rewind-test-server.py" "$OUT/recording.mp3" "$PORT" > "$OUT/rewind-server.txt" 2>&1 &
SERVER=$!
trap 'kill $SERVER 2>/dev/null; rm -f "$OUT/recording.mp3"' EXIT
sleep 2
ctl() { curl -s --max-time 5 "http://127.0.0.1:$PORT/ctl/$1"; }
[ -n "$(ctl stats)" ] || { echo "::error::test station does not run"; cat "$OUT/rewind-server.txt"; exit 1; }

check() { # condition result ($? has to come first: $(...) in the text would change it), text
  if [ "$1" = 0 ]; then echo "ok      $2" | tee -a "$LOG"; else
    echo "FAILED  $2" | tee -a "$LOG"
    echo "::error::rewind (API ${API_LEVEL:-?}): $2"
    status=1
  fi
}
steps() { # steps, seconds to wait at most; prints what they logged
  # Otherwise the end of the last steps would count as the end of these.
  adb logcat -b main -c
  adb shell am broadcast -n "$P/.ServiceStartTestReceiver" --es steps "$1" \
    --es live "$HOST/live" --es other "$HOST/other" --es ogg "$HOST/ogg" >/dev/null
  RESULT=""
  for _ in $(seq "$2"); do
    sleep 1
    RESULT=$(adb logcat -b main -d -s ServiceStartTest:I | tr -d '\r')
    case "$RESULT" in *"steps done"*) break ;; esac
  done
  echo "$RESULT" | grep -E 'state |watched' | sed 's/.*ServiceStartTest: /        /' | tee -a "$LOG"
}
field() { # state name, field
  echo "$RESULT" | grep "state $1 " | tail -1 | sed -n "s/.* $2=\([^ ]*\) .*/\1/p"
}
title() { echo "$RESULT" | grep "state $1 " | tail -1 | sed -n 's/.*title=\(.*[^ ]\) *$/\1/p'; }
between() { [ -n "$1" ] && [ "$1" -ge "$2" ] && [ "$1" -le "$3" ]; }
number() { ctl stats | sed -n "s/.*$1=\([0-9]*\).*/\1/p"; }
open_buffers() { adb shell "ls -l /proc/\$(pidof $P)/fd 2>/dev/null" | grep -c 'cache/timeshift.*deleted'; }
buffer_files() { adb shell "find /data/data/$P/cache/timeshift -type f 2>/dev/null" | grep -c part; }
start_app() {
  adb shell am start -W -n "$P/.MainActivity" >/dev/null 2>&1
  sleep 8
}

start_app
echo "== switched off" | tee -a "$LOG"
ctl reset >/dev/null
steps "rewind:off,play:live,wait:15000,back:10000,state:off" 40
[ "$(field off playing)" = true ] && [ "$(field off status)" = OFF ] && [ "$(field off behindMs)" = 0 ]; check $? "off: plays, no rewinding"
[ "$(number total)" = 1 ]; check $? "off: one connection ($(ctl stats))"
! adb shell "ls /data/data/$P/cache" | grep -q timeshift; check $? "off: no buffer folder"

echo "== switched on" | tee -a "$LOG"
steps "stop,wait:1000" 10
# The station notices the end of the last connection only when it sends again.
for _ in 1 2 3 4 5 6 7 8 9 10; do [ "$(number open)" = 0 ] && break; sleep 1; done
ctl reset >/dev/null
steps "rewind:on,wait:500,play:live,wait:65000,state:live,back:30000,wait:5000,state:back,wait:15000,state:later" 120
[ "$(field live status)" = READY ] && [ "$(field live live)" = true ] && [ "$(field live playing)" = true ]; check $? "on: plays live"
between "$(field live lengthMs)" 55000 80000; check $? "timeline is as long as the station ran ($(field live lengthMs) ms)"
between "$(field live songs)" 3 6; check $? "song marks ($(field live songs))"
[ "$(field back playing)" = true ] && between "$(field back behindMs)" 28000 33500; check $? "30 s back: plays there ($(field back behindMs) ms)"
[ "$(field later playing)" = true ] && between "$(field later behindMs)" 28000 33500; check $? "stays there while playing on ($(field later behindMs) ms)"
[ -n "$(title back)" ] && [ "$(title back)" != "$(title live)" ]; check $? "title of the audible moment ('$(title live)' -> '$(title back)')"
[ "$(number total)" = 1 ] && [ "$(number max)" = 1 ]; check $? "still one connection ($(ctl stats))"
[ "$(open_buffers)" -ge 1 ] && [ "$(buffer_files)" = 0 ]; check $? "buffer without a file name (open $(open_buffers), files $(buffer_files))"
adb shell dumpsys media_session | grep -A40 "$P" | grep -oE 'state=(PLAYING|PAUSED|BUFFERING)[^,]*' | head -1 | grep -q PLAYING; check $? "media session plays"

echo "== network loss while 30 s back" | tee -a "$LOG"
( sleep 4; ctl down >/dev/null; sleep 12; ctl up >/dev/null ) &
# Long enough to hear what came after the gap as well.
steps "watch:52000,state:afterloss" 80
between "$(echo "$RESULT" | sed -n 's/.*watched silentMs=\([0-9]*\).*/\1/p')" 0 300; check $? "no interruption"
# The lost 12 s cannot be heard, so the rest of the 30 s is left; it must not count as live.
[ "$(field afterloss live)" = false ] && between "$(field afterloss behindMs)" 14000 26000; check $? "still behind live after the gap ($(field afterloss behindMs) ms)"

echo "== song, live, pause" | tee -a "$LOG"
steps "firstsong,wait:3000,state:song,live,wait:4000,state:live2,toggle,wait:20000,state:paused,toggle,wait:3000,state:resumed,wait:40000,state:caughtup" 110
[ "$(field song playing)" = true ] && between "$(field song behindMs)" 60000 400000; check $? "plays the oldest song ($(field song behindMs) ms)"
[ "$(field live2 playing)" = true ] && [ "$(field live2 live)" = true ] && [ "$(field live2 behindMs)" = 0 ]; check $? "back to live"
[ "$(field paused playing)" = false ]; check $? "paused"
[ "$(field resumed playing)" = true ] && between "$(field resumed behindMs)" 15000 25000; check $? "goes on at the pause ($(field resumed behindMs) ms)"
[ "$(field caughtup playing)" = true ] && [ "$(field caughtup live)" = true ]; check $? "then live again after the gap"

echo "== buffering while paused" | tee -a "$LOG"
ctl reset >/dev/null
steps "rewind:paused,wait:500,toggle,wait:25000,state:pausedbuffer,toggle,wait:30000,state:after" 80
[ "$(field after playing)" = true ] && between "$(field after behindMs)" 20000 32000; check $? "nothing missed ($(field after behindMs) ms behind; needs an unmetered network)"

echo "== network loss while live" | tee -a "$LOG"
( sleep 6; ctl down >/dev/null; sleep 20; ctl up >/dev/null ) &
steps "live,wait:62000,state:recovered" 80
[ "$(field recovered playing)" = true ] && [ "$(field recovered live)" = true ]; check $? "recovers to live"

echo "== other station, other format, stop" | tee -a "$LOG"
steps "play:other,wait:12000,state:other" 30
[ "$(field other playing)" = true ] && [ "$(field other behindMs)" = 0 ] && between "$(field other lengthMs)" 1 25000; check $? "new station, new buffer ($(field other lengthMs) ms)"
[ "$(open_buffers)" = 1 ]; check $? "old buffer is gone (open $(open_buffers))"
steps "play:ogg,wait:3000,state:ogg,play:live,wait:10000" 30
[ "$(field ogg status)" = UNSUPPORTED ]; check $? "other format is recognised"
steps "stop,wait:2000,state:stopped" 15
[ "$(field stopped status)" = OFF ] && [ "$(open_buffers)" = 0 ] && [ "$(buffer_files)" = 0 ]; check $? "stop frees everything (open $(open_buffers), files $(buffer_files))"

echo "== process killed while playing" | tee -a "$LOG"
steps "play:live,wait:10000,state:beforekill" 25
before=$(open_buffers)
adb shell "kill -9 \$(pidof $P)"
sleep 2
[ "$before" -ge 1 ] && [ "$(buffer_files)" = 0 ]; check $? "nothing is left after the process ends (open before: $before, files $(buffer_files))"

adb logcat -b crash -d | grep -A15 "$P" | tee -a "$LOG" | grep -q FATAL && check 1 "no crash"
adb shell am force-stop "$P"
{
  echo "### Rewind (API ${API_LEVEL:-?})"
  echo '```'
  cat "$LOG"
  echo '```'
} >> "$SUMMARY"
exit $status
