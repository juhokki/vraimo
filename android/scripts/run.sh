#!/usr/bin/env bash
# Builds the debug app, installs it on a running emulator or device, and opens it.
#
#   android/scripts/run.sh [serial]        without one: the connected device, or pick one if there are several
#
# It also makes the device's localhost:$VRAIMO_PORT (default 8080) reach the Vraimo server on this machine.
#
# Start an emulator first with android/scripts/emulator.sh (in another terminal: it stays open).
set -euo pipefail

SDK="${ANDROID_HOME:-$HOME/Android/Sdk}"
ADB="$SDK/platform-tools/adb"
ANDROID_DIR="$(cd "$(dirname "$0")/.." && pwd)"
APP_ID="app.vraimo"
PORT="${VRAIMO_PORT:-8080}"

# Gradle needs a JDK: use Android Studio's bundled one unless JAVA_HOME or a java command is already there.
if [ -z "${JAVA_HOME:-}" ] && ! command -v java >/dev/null; then
  for jbr in /snap/android-studio/current/jbr /opt/android-studio/jbr "$HOME/android-studio/jbr"; do
    [ -x "$jbr/bin/java" ] && export JAVA_HOME="$jbr" && break
  done
fi
export ANDROID_HOME="$SDK"

if [ -n "${1:-}" ]; then
  export ANDROID_SERIAL="$1"
else
  mapfile -t devices < <("$ADB" devices | awk 'NR > 1 && $2 == "device" {print $1}')
  case ${#devices[@]} in
    0) echo "No emulator or device connected. Start one with: android/scripts/emulator.sh" >&2; exit 1 ;;
    1) export ANDROID_SERIAL="${devices[0]}" ;;
    *)
      # Label emulators with their own names (emulator-5554 → its AVD), devices with their model.
      labels=()
      for d in "${devices[@]}"; do
        if [[ $d == emulator-* ]]; then name="$("$ADB" -s "$d" emu avd name 2>/dev/null | head -1 | tr -d '\r')"
        else name="$("$ADB" -s "$d" shell getprop ro.product.model 2>/dev/null | tr -d '\r')"; fi
        labels+=("$d${name:+ ($name)}")
      done
      echo "Which device?"
      PS3="Number: "
      select choice in "${labels[@]}"; do
        [ -n "$choice" ] && break
        echo "Pick a number from the list."
      done
      [ -n "${choice:-}" ] || exit 1
      export ANDROID_SERIAL="${choice%% *}"
      ;;
  esac
fi

echo "Building and installing on $ANDROID_SERIAL"
# bash: gradlew may not have its executable bit in a checkout.
(cd "$ANDROID_DIR" && bash gradlew --console=plain installDebug)

# The device's localhost:$PORT reaches the Vraimo server on this machine. emulator.sh sets this up too, but it is
# lost when adb restarts, and an emulator started elsewhere (Android Studio) or a USB device never had it.
"$ADB" reverse "tcp:$PORT" "tcp:$PORT" >/dev/null && echo "Its localhost:$PORT reaches this machine's port $PORT"

echo "Opening $APP_ID"
# Not "am start -W": a system screen in front (Google TV's sign-in or profile prompt) keeps it waiting for ever.
"$ADB" shell am start -n "$APP_ID/.MainActivity" >/dev/null
for _ in $(seq 1 10); do
  "$ADB" shell dumpsys window | grep -q "mCurrentFocus=.*$APP_ID" && { echo "$APP_ID is open"; exit 0; }
  sleep 1
done
echo "$APP_ID was started but another screen is in front (e.g. a Google TV prompt): press Back on the emulator." >&2
