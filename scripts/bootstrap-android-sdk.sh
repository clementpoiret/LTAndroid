#!/usr/bin/env bash
# Installs the writable Android SDK packages and creates the emulator image used by the instrumented tests.
set -euo pipefail

readonly AVD_NAME="ltandroid-api35"
readonly SYSTEM_IMAGE="system-images;android-35;google_apis;x86_64"

for tool in sdkmanager avdmanager; do
    if ! command -v "$tool" >/dev/null; then
        cat >&2 <<MSG
error: '$tool' is not on PATH.
  NixOS / devenv:  run this script from inside 'devenv shell'.
  Other systems:   install the Android Command-Line Tools and add cmdline-tools/latest/bin to PATH:
                   https://developer.android.com/studio#command-line-tools-only
MSG
        exit 1
    fi
done
: "${ANDROID_HOME:?ANDROID_HOME must point to a writable SDK directory}"

mkdir -p "$ANDROID_HOME" "${ANDROID_AVD_HOME:-$HOME/.android/avd}"

# 'yes' dies from SIGPIPE once sdkmanager exits, which pipefail would otherwise report as a failure.
{ yes || true; } | sdkmanager --sdk_root="$ANDROID_HOME" --licenses
sdkmanager --sdk_root="$ANDROID_HOME" --install \
    "platforms;android-37.2" \
    "build-tools;37.0.0" \
    "platform-tools" \
    "emulator" \
    "$SYSTEM_IMAGE"

# avdmanager ignores ANDROID_HOME and looks for the system image around its own installation.
export AVDMANAGER_OPTS="-Dcom.android.sdkmanager.toolsdir=$ANDROID_HOME/cmdline-tools/latest"
existing_avds="$(avdmanager list avd -c)"
if ! grep -qx "$AVD_NAME" <<<"$existing_avds"; then
    echo no | avdmanager create avd -n "$AVD_NAME" -k "$SYSTEM_IMAGE" --device pixel_7
fi

echo "Android SDK ready in $ANDROID_HOME (AVD: $AVD_NAME)"
