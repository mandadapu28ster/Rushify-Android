#!/usr/bin/env bash
# Drive the Android emulator and the Rushify app entirely from the command line (no Android Studio needed).
# Built so an AI coding session (or you) can: boot -> install -> sign in to a LOCAL server -> tap/type/screenshot -> test.
#
#   scripts/emu.sh start [--window]     boot AVD Pixel_10 (headless by default) and wait until ready
#   scripts/emu.sh stop                 shut the emulator down
#   scripts/emu.sh status               emulator + app state
#   scripts/emu.sh install              build and install the debug APK
#   scripts/emu.sh fresh [user] [server]  wipe app data, then sign in via the debug receiver (LOCAL servers only)
#   scripts/emu.sh launch | kill        start / force-stop the app
#   scripts/emu.sh shot [name]          screenshot -> build/shots/<name>.png (path is printed; open it with an image viewer/Read)
#   scripts/emu.sh ui                   list on-screen texts and tappable elements with their coordinates
#   scripts/emu.sh tap-text "Holdings"  tap the element whose text/content-description contains the text
#   scripts/emu.sh tap X Y | swipe X1 Y1 X2 Y2 [ms] | text "abc" | key BACK|HOME|ENTER
#   scripts/emu.sh logs [--errors]      app logcat (since last clear); `logs --clear` to reset
#   scripts/emu.sh test-unit            ./gradlew :app:testDebugUnitTest
#   scripts/emu.sh test-device [class]  ./gradlew :app:connectedDebugAndroidTest (needs the emulator)
#
# SAFETY: `fresh`/`login` refuse any server that is not local (localhost, 127.*, 10.0.2.2, 192.168.*). The production
# server must never be used for automated testing (3 manual syncs/day quota, lockout after wrong passwords). `fresh`
# always clears app data first because the emulator may hold a saved session pointing at a real server.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
ADB="$ANDROID_HOME/platform-tools/adb"
EMU="$ANDROID_HOME/emulator/emulator"
AVD="${RUSHIFY_AVD:-Pixel_10}"
PKG=com.rushify.mobile
DEFAULT_SERVER="${RUSHIFY_LOCAL_SERVER:-http://10.0.2.2:28100}"     # how the emulator sees the host
LOCAL_PASSWORD="${RUSHIFY_LOCAL_PASSWORD:-PerfUser1!ChangeMe}"      # mock-data users from the local Rushify test server
SHOTS="$ROOT/build/shots"

die() { echo "emu.sh: $*" >&2; exit 1; }
online() { "$ADB" devices | awk 'NR>1 && $2=="device"{f=1} END{exit !f}'; }
need_dev() { online || die "no emulator online - run: scripts/emu.sh start"; }

is_local() {
  case "$1" in
    http://localhost*|http://127.*|http://10.0.2.2*|http://192.168.*|http://10.*) return 0 ;;
    *) return 1 ;;
  esac
}

host_url() { echo "$1" | sed 's#//10\.0\.2\.2#//localhost#'; }   # curl runs on the host, not in the emulator

cmd_start() {
  if online; then echo "emulator already online"; return 0; fi
  local win=(-no-window); [[ "${1:-}" == "--window" ]] && win=()
  nohup "$EMU" -avd "$AVD" "${win[@]}" -no-audio -no-boot-anim -no-snapshot-save >/tmp/rushify-emulator.log 2>&1 &
  echo "booting $AVD (log: /tmp/rushify-emulator.log) ..."
  "$ADB" wait-for-device
  for _ in $(seq 1 180); do
    [[ "$("$ADB" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == "1" ]] && break
    sleep 2
  done
  "$ADB" shell settings put global window_animation_scale 0 >/dev/null
  "$ADB" shell settings put global transition_animation_scale 0 >/dev/null
  "$ADB" shell settings put global animator_duration_scale 0 >/dev/null
  echo "ready: $("$ADB" devices | awk 'NR==2{print $1}')"
}

cmd_stop() { online && "$ADB" emu kill >/dev/null 2>&1 || true; echo "emulator stopped"; }

cmd_status() {
  if online; then
    echo "emulator: online ($("$ADB" devices | awk 'NR==2{print $1}'))"
    "$ADB" shell pm list packages "$PKG" | grep -q "$PKG" && echo "app: installed" || echo "app: not installed"
    "$ADB" shell pidof "$PKG" >/dev/null 2>&1 && echo "app: running" || echo "app: not running"
  else
    echo "emulator: offline"
  fi
}

cmd_install() { need_dev; (cd "$ROOT" && ./gradlew :app:installDebug -q); echo "installed"; }

cmd_fresh() {
  need_dev
  local user="${1:-perf_user_001}" server="${2:-$DEFAULT_SERVER}"
  is_local "$server" || die "refusing non-local server '$server'"
  "$ADB" shell pm clear "$PKG" >/dev/null 2>&1 || true
  "$ADB" shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true   # no permission dialog
  local resp token
  resp="$(curl -sf -X POST "$(host_url "$server")/api/auth/login" -H 'Content-Type: application/json' \
          -d "{\"username\":\"$user\",\"password\":\"$LOCAL_PASSWORD\"}")" || die "login to $server failed (is the local Rushify server running?)"
  token="$(printf '%s' "$resp" | python3 -c 'import sys,json;print(json.load(sys.stdin)["access_token"])')"
  # verify before handing it to the app (pasted/long tokens can be truncated)
  [[ "$(curl -s -o /dev/null -w '%{http_code}' -H "Authorization: Bearer $token" "$(host_url "$server")/api/auth/me")" == "200" ]] || die "token check failed"
  "$ADB" shell am start -n "$PKG/.MainActivity" >/dev/null 2>&1 || true
  sleep 2
  "$ADB" shell am broadcast -n "$PKG/.DebugLoginReceiver" --es server "$server" --es token "$token" >/dev/null
  sleep 2
  echo "signed in as $user against $server"
}

cmd_launch() { need_dev; "$ADB" shell am start -n "$PKG/.MainActivity" >/dev/null; echo "launched"; }
cmd_kill()   { need_dev; "$ADB" shell am force-stop "$PKG"; echo "stopped app"; }

cmd_shot() {
  need_dev; mkdir -p "$SHOTS"
  local f="$SHOTS/${1:-shot-$(date +%H%M%S)}.png"
  "$ADB" exec-out screencap -p > "$f"
  echo "$f"
}

ui_dump() {
  "$ADB" shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
  "$ADB" exec-out cat /sdcard/ui.xml
}

cmd_ui() {
  need_dev
  ui_dump | python3 -c '
import sys, re, xml.etree.ElementTree as ET
root = ET.fromstring(sys.stdin.read())
for n in root.iter("node"):
    t = (n.get("text") or n.get("content-desc") or "").strip()
    if not t and n.get("clickable") != "true": continue
    m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.get("bounds") or "")
    if not m: continue
    x1, y1, x2, y2 = map(int, m.groups())
    print("%-6s (%4d,%4d)  %s" % ("TAP" if n.get("clickable") == "true" else "text", (x1 + x2) // 2, (y1 + y2) // 2, t[:80]))
'
}

cmd_tap_text() {
  need_dev; local want="$1"
  local xy
  xy="$(ui_dump | WANT="$want" python3 -c '
import sys, re, os, xml.etree.ElementTree as ET
want = os.environ["WANT"].lower()
for n in ET.fromstring(sys.stdin.read()).iter("node"):
    t = ((n.get("text") or "") + " " + (n.get("content-desc") or "")).lower()
    if want in t:
        m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.get("bounds") or "")
        if m:
            x1, y1, x2, y2 = map(int, m.groups()); print((x1 + x2) // 2, (y1 + y2) // 2); break
')"
  [[ -n "$xy" ]] || die "no element with text '$want' on screen (try: scripts/emu.sh ui)"
  "$ADB" shell input tap $xy; echo "tapped '$want' at $xy"
}

cmd_logs() {
  need_dev
  if [[ "${1:-}" == "--clear" ]]; then "$ADB" logcat -c; echo "log cleared"; return; fi
  local pid; pid="$("$ADB" shell pidof "$PKG" 2>/dev/null | awk '{print $1}')"
  local args=(-d); [[ -n "$pid" ]] && args+=(--pid "$pid")
  [[ "${1:-}" == "--errors" ]] && args+=("*:E")
  "$ADB" logcat "${args[@]}" | tail -n "${LINES_MAX:-80}"
}

cmd_test_unit()   { (cd "$ROOT" && ./gradlew :app:testDebugUnitTest); }
cmd_test_device() {
  need_dev
  local extra=(); [[ -n "${1:-}" ]] && extra=("-Pandroid.testInstrumentationRunnerArguments.class=$1")
  (cd "$ROOT" && ./gradlew :app:connectedDebugAndroidTest "${extra[@]}")
}

sub="${1:-}"; shift || true
case "$sub" in
  start) cmd_start "$@" ;;
  stop) cmd_stop ;;
  status) cmd_status ;;
  install) cmd_install ;;
  fresh|login) cmd_fresh "$@" ;;
  launch) cmd_launch ;;
  kill) cmd_kill ;;
  shot) cmd_shot "$@" ;;
  ui) cmd_ui ;;
  tap-text) cmd_tap_text "$1" ;;
  tap) need_dev; "$ADB" shell input tap "$1" "$2" ;;
  swipe) need_dev; "$ADB" shell input swipe "$1" "$2" "$3" "$4" "${5:-300}" ;;
  text) need_dev; "$ADB" shell input text "$(printf '%s' "$1" | sed 's/ /%s/g')" ;;
  key) need_dev; "$ADB" shell input keyevent "KEYCODE_$1" ;;
  logs) cmd_logs "$@" ;;
  test-unit) cmd_test_unit ;;
  test-device) cmd_test_device "$@" ;;
  *) sed -n '2,24p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'; exit 1 ;;
esac
