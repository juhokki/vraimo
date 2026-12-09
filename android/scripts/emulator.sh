#!/usr/bin/env bash
# Starts an Android emulator you choose and keeps running while it does: stopping this script (Ctrl+C, or closing
# its terminal) shuts the emulator down, and closing the emulator ends the script.
#
#   android/scripts/emulator.sh [avd]      without a name, pick from the emulators that exist
#
# Once booted, the emulator's localhost:$VRAIMO_PORT (default 8080) reaches the Vraimo server on this machine,
# so the app can use http://localhost:8080.
set -euo pipefail

PORT="${VRAIMO_PORT:-8080}"
SDK="${ANDROID_HOME:-$HOME/Android/Sdk}"
EMULATOR="$SDK/emulator/emulator"
ADB="$SDK/platform-tools/adb"
AVD_HOME="${ANDROID_AVD_HOME:-$HOME/.android/avd}"

mapfile -t AVDS < <("$EMULATOR" -list-avds 2>/dev/null | grep -v '^INFO')
if [ ${#AVDS[@]} -eq 0 ]; then
  echo "No emulators found. Create one in Android Studio's Device Manager or with avdmanager." >&2
  exit 1
fi

if [ -n "${1:-}" ]; then
  AVD="$1"
  printf '%s\n' "${AVDS[@]}" | grep -qxF -- "$AVD" || {
    echo "No emulator named '$AVD'. Available:" >&2
    printf '  %s\n' "${AVDS[@]}" >&2
    exit 1
  }
else
  echo "Which emulator?"
  PS3="Number: "
  select AVD in "${AVDS[@]}"; do
    [ -n "$AVD" ] && break
    echo "Pick a number from the list."
  done
  [ -n "${AVD:-}" ] || exit 1
fi

# Process ids of emulators running this AVD (their command line has "-avd <name>").
avd_pids() {
  local pid
  for pid in $(pgrep -f 'qemu-system' || true); do
    tr '\0' '\n' <"/proc/$pid/cmdline" 2>/dev/null | grep -A1 -x -- '-avd' | tail -n +2 | grep -qxF -- "$AVD" && echo "$pid"
  done
  return 0
}

if [ -n "$(avd_pids)" ]; then
  echo "$AVD is already running (pid $(avd_pids | tr '\n' ' ')). Close it first, or use it as it is." >&2
  exit 1
fi

# A VM or machine shut down with the emulator open leaves a lock naming a process id that may since belong to
# another program; the emulator then refuses to start. Nothing runs this AVD (checked above), so it is stale.
AVD_DIR="$(sed -n 's/^path=//p' "$AVD_HOME/$AVD.ini" 2>/dev/null)"
rm -f "${AVD_DIR:-$AVD_HOME/$AVD.avd}/hardware-qemu.ini.lock"

LOG="$(mktemp "${TMPDIR:-/tmp}/emulator-XXXXXX.log")"
echo "Starting $AVD (emulator log: $LOG)"
# Its own session: Ctrl+C or a closing terminal then reaches only this script, which shuts the emulator down
# cleanly (a killed emulator leaves the lock above behind).
setsid "$EMULATOR" -avd "$AVD" >"$LOG" 2>&1 </dev/null &
EMU_PID=$!
SERIAL=""

shutdown_emulator() {
  trap - INT TERM HUP
  kill -0 "$EMU_PID" 2>/dev/null || exit 0
  echo
  echo "Shutting down $AVD..."
  [ -n "$SERIAL" ] && "$ADB" -s "$SERIAL" emu kill >/dev/null 2>&1 || kill -TERM "$EMU_PID" 2>/dev/null || true
  for _ in $(seq 1 30); do
    kill -0 "$EMU_PID" 2>/dev/null || { echo "$AVD closed."; exit 0; }
    sleep 1
  done
  echo "$AVD did not close in 30 s; killing it." >&2
  kill -KILL "$EMU_PID" 2>/dev/null || true
  exit 1
}
trap shutdown_emulator INT TERM HUP

started_or_die() {
  kill -0 "$EMU_PID" 2>/dev/null && return
  echo "The emulator exited during start-up. Last lines of $LOG:" >&2
  grep -v libunwind "$LOG" | tail -5 >&2
  exit 1
}

# The new emulator's adb serial (emulator-5554 etc.): the one reporting this AVD's name.
echo -n "Waiting for $AVD to start"
for _ in $(seq 1 180); do
  started_or_die
  for s in $("$ADB" devices 2>/dev/null | awk '/^emulator-/ {print $1}'); do
    [ "$("$ADB" -s "$s" emu avd name 2>/dev/null | head -1 | tr -d '\r')" = "$AVD" ] && SERIAL="$s"
  done
  [ -n "$SERIAL" ] && break
  echo -n "."
  sleep 1
done
[ -n "$SERIAL" ] || { echo; echo "Timed out waiting for $AVD to connect to adb" >&2; shutdown_emulator; }

for _ in $(seq 1 300); do
  started_or_die
  [ "$("$ADB" -s "$SERIAL" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ] && break
  echo -n "."
  sleep 2
done
echo
[ "$("$ADB" -s "$SERIAL" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ] \
  || { echo "Timed out waiting for $AVD to boot" >&2; shutdown_emulator; }

"$ADB" -s "$SERIAL" reverse "tcp:$PORT" "tcp:$PORT" >/dev/null
# A restored snapshot keeps the clock from when it was saved, and Android only syncs it now and then: sync now,
# or the guide shows the wrong programmes.
"$ADB" -s "$SERIAL" shell cmd network_time_update_service force_refresh >/dev/null 2>&1 || true

echo "$AVD is ready as $SERIAL; its localhost:$PORT reaches this machine's port $PORT."
echo "Press Ctrl+C (or close this terminal) to shut it down."

# Until the emulator closes. wait returns early when a signal arrives; the trap then shuts it down.
while kill -0 "$EMU_PID" 2>/dev/null; do
  wait "$EMU_PID" 2>/dev/null || true
done
echo "$AVD closed."
