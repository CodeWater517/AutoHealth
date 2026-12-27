#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
if [[ -z ${AUTOHEALTH_KEYSTORE:-} ]]; then
    export AUTOHEALTH_KEYSTORE="$PWD/.secrets/release.p12"
    export AUTOHEALTH_KEY_ALIAS=autohealth
    AUTOHEALTH_STORE_PASSWORD=$(cat .secrets/release.password)
    export AUTOHEALTH_STORE_PASSWORD
    export AUTOHEALTH_KEY_PASSWORD="$AUTOHEALTH_STORE_PASSWORD"
fi
: "${AUTOHEALTH_KEY_ALIAS:?missing key alias}" "${AUTOHEALTH_STORE_PASSWORD:?missing store password}"
: "${AUTOHEALTH_KEY_PASSWORD:?missing key password}"
[[ "$AUTOHEALTH_KEYSTORE" == /* && -r "$AUTOHEALTH_KEYSTORE" ]] || {
    echo "Provide the absolute path to an existing keystore" >&2
    exit 1
}
if [[ -z ${AUTOHEALTH_ORIGIN:-} && -f .secrets/server-origin ]]; then
    export AUTOHEALTH_ORIGIN="$(cat .secrets/server-origin)"
fi
cd android
./gradlew testDebugUnitTest lintRelease assembleRelease
echo "Signed APK: $PWD/app/build/outputs/apk/release/app-release.apk"
