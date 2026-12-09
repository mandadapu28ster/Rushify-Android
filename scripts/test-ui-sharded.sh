#!/usr/bin/env bash
# Run the instrumented UI suite in N parallel shards, one emulator per shard, and merge the results.
#
#   scripts/test-ui-sharded.sh [-n SHARDS] [-c CLASS_OR_CLASS#method] [--no-build] [--keep]
#
#   -n N         number of shards/emulators (default 3; each emulator uses ~4 cores)
#   -c CLASS     only run this test class (or Class#method), still split across the shards
#   --no-build   reuse the APKs already built under app/build/outputs/apk
#   --fresh      do not reuse emulators that are already running; start N clean ones (a long-running emulator gets slower)
#   --keep       leave the emulators this script started running (default: shut them down on exit)
#
# Emulators already online are reused first (and never shut down). Missing ones are started from $RUSHIFY_UI_AVD
# (default Pixel_API35) on distinct ports. Each one gets its own throw-away APFS-cloned copy of the AVD (instant, no extra
# disk until written, deleted on exit), because an emulator that was started without -read-only locks the original AVD.
# The debug and androidTest APKs are installed once per emulator, then `am instrument -e numShards N -e shardIndex i`
# runs shard i on emulator i. Exit status is 0 only if every shard finished and nothing failed. Tests only ever talk to
# an in-process MockWebServer, never to a real server.
set -uo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
ADB="$ANDROID_HOME/platform-tools/adb"
EMU="$ANDROID_HOME/emulator/emulator"
AVD="${RUSHIFY_UI_AVD:-Pixel_API35}"
RUNNER="com.rushify.mobile.test/androidx.test.runner.AndroidJUnitRunner"
APK="$ROOT/app/build/outputs/apk/debug/app-debug.apk"
TEST_APK="$ROOT/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
BASE_PORT="${RUSHIFY_UI_BASE_PORT:-5580}"

N=3; CLASS=""; BUILD=1; KEEP=0; FRESH=0
while [ $# -gt 0 ]; do
  case "$1" in
    -n) N="$2"; shift 2 ;;
    -c) CLASS="$2"; shift 2 ;;
    --no-build) BUILD=0; shift ;;
    --keep) KEEP=1; shift ;;
    --fresh) FRESH=1; shift ;;
    *) echo "unknown argument: $1" >&2; exit 2 ;;
  esac
done
case "$N" in ''|*[!0-9]*|0) echo "-n must be a positive integer" >&2; exit 2 ;; esac
[ -n "$CLASS" ] && [[ "$CLASS" != *.* ]] && CLASS="com.rushify.mobile.$CLASS"

OUT="$(mktemp -d "${TMPDIR:-/tmp}/rushify-ui-shards.XXXXXX")"
CLONES=()             # AVD clones created here (removed on exit)
STARTED=()            # serials this script started (only these are shut down)
START_PIDS=()
cleanup() {
  if [ "$KEEP" = 0 ]; then
    for s in ${STARTED[@]+"${STARTED[@]}"}; do "$ADB" -s "$s" emu kill >/dev/null 2>&1; done
    for p in ${START_PIDS[@]+"${START_PIDS[@]}"}; do kill "$p" >/dev/null 2>&1; done
    sleep 3
  fi
  for c in ${CLONES[@]+"${CLONES[@]}"}; do rm -rf "$HOME/.android/avd/$c.avd" "$HOME/.android/avd/$c.ini"; done
}
trap cleanup EXIT
trap 'exit 130' INT TERM

T0=$(date +%s)
if [ "$BUILD" = 1 ]; then
  echo "== building debug + androidTest APKs"
  (cd "$ROOT" && ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest --offline -q) || { echo "build failed" >&2; exit 1; }
fi
[ -f "$APK" ] && [ -f "$TEST_APK" ] || { echo "APKs missing under app/build/outputs/apk" >&2; exit 1; }

# ---- emulators: reuse online ones, start the rest
SERIALS=()
[ "$FRESH" = 1 ] || while read -r s; do [ -n "$s" ] && SERIALS+=("$s"); done < <("$ADB" devices | awk 'NR>1 && $2=="device" && $1 ~ /^emulator-/ {print $1}' | head -n "$N")
echo "== reusing ${#SERIALS[@]} running emulator(s): ${SERIALS[*]:-none}"
port="$BASE_PORT"
while [ ${#SERIALS[@]} -lt "$N" ]; do
  while "$ADB" devices | grep -q "emulator-$port" || lsof -iTCP:"$port" -sTCP:LISTEN >/dev/null 2>&1; do port=$((port + 2)); done
  clone="${AVD}_shard$port"; src="$HOME/.android/avd/$AVD.avd"; dst="$HOME/.android/avd/$clone.avd"
  rm -rf "$dst"; mkdir -p "$dst"; CLONES+=("$clone")
  for f in "$src"/*; do case "$(basename "$f")" in *.lock|snapshots|hardware-qemu.ini|multiinstance.lock|tmpAdbCmds|read-snapshot.txt) ;; *) cp -c -R "$f" "$dst/" ;; esac; done
  printf 'avd.ini.encoding=UTF-8\npath=%s\npath.rel=avd/%s.avd\ntarget=android-35\n' "$dst" "$clone" > "$HOME/.android/avd/$clone.ini"
  sed -i '' "s/^AvdId=.*/AvdId=$clone/; s/^avd.ini.displayname=.*/avd.ini.displayname=$clone/" "$dst/config.ini"
  echo "== starting $clone on port $port"
  "$EMU" -avd "$clone" -port "$port" -no-audio -no-snapshot-save -no-snapshot-load -no-boot-anim -no-window >"$OUT/emu-$port.log" 2>&1 &
  START_PIDS+=("$!"); STARTED+=("emulator-$port"); SERIALS+=("emulator-$port")
  port=$((port + 2))
done

boot_and_prepare() {   # $1 serial: wait for boot, speed settings, install both APKs once
  local s="$1"
  "$ADB" -s "$s" wait-for-device
  until [ "$("$ADB" -s "$s" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ]; do sleep 2; done
  for k in window_animation_scale transition_animation_scale animator_duration_scale; do "$ADB" -s "$s" shell settings put global $k 0; done
  "$ADB" -s "$s" shell settings put global stay_on_while_plugged_in 7 >/dev/null 2>&1
  "$ADB" -s "$s" shell input keyevent 82 >/dev/null 2>&1
  "$ADB" -s "$s" install -r -t "$APK" >"$OUT/install-$s.log" 2>&1 && "$ADB" -s "$s" install -r -t "$TEST_APK" >>"$OUT/install-$s.log" 2>&1
}
pids=()
for s in "${SERIALS[@]}"; do boot_and_prepare "$s" & pids+=("$!"); done
for p in "${pids[@]}"; do wait "$p" || { echo "emulator setup/install failed (see $OUT)" >&2; exit 1; }; done
T1=$(date +%s)
echo "== emulators ready and APKs installed in $((T1 - T0)) s; running $N shard(s)"

# ---- run the shards in parallel
pids=()
for i in "${!SERIALS[@]}"; do
  args=(-w -r -e numShards "$N" -e shardIndex "$i")
  [ -n "$CLASS" ] && args+=(-e class "$CLASS")
  "$ADB" -s "${SERIALS[$i]}" shell am instrument "${args[@]}" "$RUNNER" >"$OUT/shard-$i.txt" 2>&1 &
  pids+=("$!")
done
for p in "${pids[@]}"; do wait "$p"; done
T2=$(date +%s)

# ---- merge
python3 - "$OUT" "$N" <<'PY'
import re, sys
out, n = sys.argv[1], int(sys.argv[2])
total = passed = failed = 0
bad = []
ok = True
for i in range(n):
    text = open(f"{out}/shard-{i}.txt", errors="replace").read()
    blocks = re.split(r"(?=INSTRUMENTATION_STATUS: class=)", text)
    sp = sf = 0
    for b in blocks:
        m = re.search(r"INSTRUMENTATION_STATUS_CODE: (-?\d+)", b)
        if not m or m.group(1) == "1":
            continue                                   # test started, or not a status block
        code = int(m.group(1)); name = (re.search(r"INSTRUMENTATION_STATUS: class=(.*)", b).group(1).strip().split(".")[-1]
                + "#" + re.search(r"INSTRUMENTATION_STATUS: test=(.*)", b).group(1).strip())
        if code == 0: sp += 1
        elif code in (-1, -2): sf += 1; bad.append(name)
    done = "INSTRUMENTATION_CODE: -1" in text
    crashed = "Process crashed" in text or "INSTRUMENTATION_RESULT: shortMsg" in text
    tail = re.search(r"^(OK \(\d+ tests?\)|FAILURES!!!.*)$", text, re.M)
    print(f"shard {i}: {sp + sf} tests, {sp} passed, {sf} failed" + ("" if done and not crashed else "  ** DID NOT FINISH CLEANLY **") + (f"  [{tail.group(1)}]" if tail else ""))
    total += sp + sf; passed += sp; failed += sf
    if not done or crashed or sp + sf == 0: ok = False
print(f"TOTAL: {total} tests, {passed} passed, {failed} failed")
for b in bad: print("  FAILED:", b)
sys.exit(0 if ok and failed == 0 else 1)
PY
RC=$?
echo "== wall clock: build+boot+install $((T1 - T0)) s, instrumentation $((T2 - T1)) s, total $(( $(date +%s) - T0 )) s; raw output: $OUT"
exit $RC
