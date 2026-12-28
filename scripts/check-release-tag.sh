#!/usr/bin/env bash
# Fails unless the current commit can be released under the given tag. The release workflow runs this too.
set -euo pipefail
cd "$(dirname "$0")/.."

if (($# != 1)); then
    echo "usage: scripts/check-release-tag.sh vX.Y.Z" >&2
    exit 2
fi
readonly TAG="$1"

fail() {
    echo "error: $1" >&2
    exit 1
}

# Reads the committed file, because uncommitted changes are not part of a tag.
version_field() {
    local revision="$1" field="$2" value
    value="$(git show "$revision:app/build.gradle.kts" | sed -nE "s/^ *$field = \"?([^\"]+)\"?\$/\1/p")"
    [[ -n "$value" ]] || fail "no $field in app/build.gradle.kts at $revision"
    echo "$value"
}

[[ "$TAG" =~ ^v[0-9]+\.[0-9]+\.[0-9]+$ ]] || fail "'$TAG' does not have the form vX.Y.Z"

version_name="$(version_field HEAD versionName)"
[[ "$TAG" == "v$version_name" ]] || fail "the tag is $TAG, but versionName is $version_name"

git merge-base --is-ancestor HEAD origin/main || fail "the commit is not on origin/main"

version_code="$(version_field HEAD versionCode)"
earlier_tags="$(git tag --list 'v[0-9]*')"
for earlier_tag in $earlier_tags; do
    [[ "$earlier_tag" != "$TAG" ]] || continue
    earlier_code="$(version_field "$earlier_tag" versionCode)"
    ((version_code > earlier_code)) ||
        fail "versionCode is $version_code, but it was already $earlier_code in $earlier_tag"
done

echo "$TAG can be released (versionCode $version_code)."
