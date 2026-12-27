#!/usr/bin/env bash
# Runs the instrumented suites on the headless ltandroid-api35 emulator, or on an emulator that is already attached.
set -euo pipefail
cd "$(dirname "$0")/.."

readonly AVD_NAME="ltandroid-api35"
readonly PACKAGE="io.github.clementpoiret.ltandroid.debug"
readonly SERVICE="$PACKAGE/io.github.clementpoiret.ltandroid.LTAndroidAccessibilityService"
readonly BOOT_TIMEOUT_SECONDS=300
readonly EMULATOR_LOG="${TMPDIR:-/tmp}/$AVD_NAME.log"

attached_emulator() {
    adb devices | awk '$1 ~ /^emulator-/ && $2 == "device" { print $1; exit }'
}

emulator_pid=""
previous_settings=()
ANDROID_SERIAL="$(attached_emulator)"
if [[ -z "$ANDROID_SERIAL" ]]; then
    ANDROID_SERIAL="emulator-5554"
    emulator -avd "$AVD_NAME" -port 5554 -gpu swiftshader_indirect -no-window -no-audio -no-boot-anim \
        -no-snapshot-save >"$EMULATOR_LOG" 2>&1 &
    emulator_pid=$!
fi
export ANDROID_SERIAL
device() { adb -s "$ANDROID_SERIAL" "$@"; }

clean_up() {
    if [[ -n "$emulator_pid" ]]; then
        # An emulator that never finished booting may not answer, so it is also stopped as a process.
        timeout 10 adb -s "$ANDROID_SERIAL" emu kill >/dev/null 2>&1 || kill "$emulator_pid" 2>/dev/null || true
        wait "$emulator_pid" || true
    else
        # Somebody else's emulator gets its settings back.
        for setting in "${previous_settings[@]}"; do
            device shell "settings put $setting" || true
        done
    fi
}
trap clean_up EXIT

deadline=$((SECONDS + BOOT_TIMEOUT_SECONDS))
until [[ "$(device shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == "1" &&
    "$(device shell getprop init.svc.bootanim 2>/dev/null | tr -d '\r')" == "stopped" ]] &&
    device shell pm path android >/dev/null 2>&1; do
    if [[ -n "$emulator_pid" ]] && ! kill -0 "$emulator_pid" 2>/dev/null; then
        echo "error: the emulator stopped, see $EMULATOR_LOG" >&2
        exit 1
    fi
    if ((SECONDS >= deadline)); then
        echo "error: $ANDROID_SERIAL did not finish booting within ${BOOT_TIMEOUT_SECONDS}s, see $EMULATOR_LOG" >&2
        exit 1
    fi
    sleep 2
done

for setting in "secure show_ime_with_hard_keyboard" "secure enabled_accessibility_services" \
    "secure accessibility_enabled" "global hide_error_dialogs"; do
    value="$(device shell "settings get $setting" | tr -d '\r')"
    if [[ "$value" == null ]]; then
        [[ "$setting" == *_services ]] && value="" || value=0
    fi
    previous_settings+=("$setting '$value'")
done
device shell settings put secure show_ime_with_hard_keyboard 1
# While a slow computer boots the emulator, its home screen can stop responding, and the dialog would cover every test.
device shell settings put global hide_error_dialogs 1

./gradlew :app:installDebug :test-harness:installDebug :storage-local:connectedDebugAndroidTest

device shell settings put secure enabled_accessibility_services "$SERVICE"
device shell settings put secure accessibility_enabled 1

./gradlew :app:connectedDebugAndroidTest
