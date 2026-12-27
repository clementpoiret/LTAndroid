#!/usr/bin/env bash
# Fails when a source or configuration change would weaken the app's local-only privacy guarantees.
set -euo pipefail
cd "$(dirname "$0")/.."

failures=0
fail() {
    echo "FAIL: $1" >&2
    failures=$((failures + 1))
}

forbid() {
    local description="$1" pattern="$2"
    shift 2
    if (($# == 0)); then
        fail "no files to scan for: $description"
        return
    fi
    local hits status=0
    hits="$(grep -nE "$pattern" "$@")" || status=$?
    case "$status" in
        0) fail "$description"$'\n'"$hits" ;;
        1) ;;
        *) fail "could not scan every file for: $description" ;;
    esac
}

mapfile -t main_sources < <(find . -path './.*' -prune -o -path '*/src/main/*' -type f -print)
mapfile -t build_files < <(find . -path './.*' -prune -o -name 'build.gradle.kts' -print)
build_files+=(gradle/libs.versions.toml settings.gradle.kts)

forbid "runtime logging or package enumeration in main sources" \
    'android\.util\.Log|HttpLoggingInterceptor|QUERY_ALL_PACKAGES' "${main_sources[@]}"
forbid "annotation processing or HTTP body logging in the build" \
    'com\.google\.devtools\.ksp|logging-interceptor' "${build_files[@]}"

python3 - <<'PY' || failures=$((failures + 1))
import sys
import xml.etree.ElementTree as ET

ANDROID = "{http://schemas.android.com/apk/res/android}"
PREMIUM_HOST = "api.languagetoolplus.com"
problems = []


def expect(condition, message):
    if not condition:
        problems.append(message)


application = ET.parse("app/src/main/AndroidManifest.xml").getroot().find("application")
expect(application.get(f"{ANDROID}allowBackup") == "false", "allowBackup must be false")

service = ET.parse("app/src/main/res/xml/accessibility_service_config.xml").getroot()
expect(service.get(f"{ANDROID}isAccessibilityTool") == "false", "isAccessibilityTool must be false")

premium = [
    config
    for config in ET.parse("app/src/main/res/xml/network_security_config.xml").getroot().iter("domain-config")
    if any((domain.text or "").strip() == PREMIUM_HOST for domain in config.findall("domain"))
]
expect(len(premium) == 1, f"exactly one domain-config must cover {PREMIUM_HOST}")
for config in premium:
    expect(config.get("cleartextTrafficPermitted") == "false", f"{PREMIUM_HOST} must forbid cleartext")
    anchors = [certificates.get("src") for certificates in config.iter("certificates")]
    expect(anchors == ["system"], f"{PREMIUM_HOST} must trust system CAs only, found {anchors}")
    domain = next(d for d in config.findall("domain") if (d.text or "").strip() == PREMIUM_HOST)
    expect(domain.get("includeSubdomains") == "true", f"{PREMIUM_HOST} must include subdomains")

for problem in problems:
    print(f"FAIL: {problem}", file=sys.stderr)
sys.exit(bool(problems))
PY

if ((failures > 0)); then
    exit 1
fi
echo "Privacy invariants hold (${#main_sources[@]} main source files scanned)."
