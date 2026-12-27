#!/usr/bin/env bash
# Drives the debug build on an attached physical device through the accessibility service's dumpsys hook.
set -euo pipefail
cd "$(dirname "$0")/.."

readonly SERVICE="io.github.clementpoiret.ltandroid.debug/io.github.clementpoiret.ltandroid.LTAndroidAccessibilityService"
readonly LOOPBACK_URL='^https?://(127\.0\.0\.1|localhost)(:[0-9]{1,5})?(/[A-Za-z0-9._/-]*)?$'

usage() {
    cat >&2 <<'MSG'
usage: scripts/run-adb-smoke.sh <command>
  install                                        build and install the debug APK
  configure <allowlist_csv> [base_url]           seed a temporary allowlist and optional server; the server must be
                                                 http(s)://127.0.0.1 or http(s)://localhost, reached by adb reverse
  replace <target_text> <replacement_text>       run one verified in-place write in the focused field
  reset                                          drop the temporary overrides
  status                                         print the current diagnostics summary
MSG
    exit 2
}

# `adb shell` joins its arguments and re-parses them on the device, so every argument needs device-side quoting.
device_quote() {
    printf "'%s'" "${1//\'/\'\\\'\'}"
}

dump_service() {
    local command="dumpsys activity service $SERVICE" argument output json
    for argument in "$@"; do
        command+=" $(device_quote "$argument")"
    done
    output="$(adb shell "$command")"
    json="$(sed -n '/LTANDROID_DIAG_JSON_BEGIN/,/LTANDROID_DIAG_JSON_END/{//!p}' <<<"$output")"
    if [[ -z "$json" ]]; then
        echo "error: no diagnostics returned. Is the debug accessibility service enabled?" >&2
        echo "$output" >&2
        exit 1
    fi
    jq '{fsmState, lastGateVerdict, lastEditOutcome, volatileTextBuffersEmpty, dormantProfile, imeFlagActive}' <<<"$json"
}

case "${1:-}" in
    install)
        (($# == 1)) || usage
        ./gradlew :app:installDebug
        ;;
    configure)
        (($# == 2)) || [[ $# == 3 && "$3" =~ $LOOPBACK_URL ]] || usage
        dump_service spike-configure "${@:2}"
        ;;
    replace)
        (($# == 3)) || usage
        dump_service spike-replace "$2" "$3"
        ;;
    reset)
        (($# == 1)) || usage
        dump_service spike-reset
        ;;
    status)
        (($# == 1)) || usage
        dump_service
        ;;
    *) usage ;;
esac
