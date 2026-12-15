#!/bin/sh
# Sign an assembled release without storing any credentials in the project.
set -eu
cd "$(dirname "$0")/.."
tools="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/Library/Android/sdk}}/build-tools/34.0.0"
input=app/build/outputs/apk/release/app-release-unsigned.apk
output=app/build/outputs/apk/release/XQBridge-arm64-v8a.apk
store="${XQBRIDGE_KEYSTORE:-$HOME/.android/xqbridge-release/release.p12}"
test -s "$input" || { echo 'Run ./gradlew assembleRelease first.' >&2; exit 1; }
test -s "$store" || { echo 'Set XQBRIDGE_KEYSTORE to the signing keystore.' >&2; exit 1; }
if [ -z "${XQBRIDGE_STORE_PASSWORD:-}" ]; then
    XQBRIDGE_STORE_PASSWORD=$(security find-generic-password -a xqbridge -s com.local.xqbridge.release -w)
fi
export XQBRIDGE_STORE_PASSWORD
"$tools/zipalign" -c 4 "$input"
"$tools/apksigner" sign --ks "$store" --ks-key-alias "${XQBRIDGE_KEY_ALIAS:-xqbridge}" \
    --ks-pass env:XQBRIDGE_STORE_PASSWORD --v4-signing-enabled false --out "$output" "$input"
unset XQBRIDGE_STORE_PASSWORD
"$tools/apksigner" verify --verbose --print-certs "$output"
