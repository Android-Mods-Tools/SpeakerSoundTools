#!/bin/sh
set -eu

cd "$(dirname "$0")/.."
sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-"$HOME/Library/Android/sdk"}}
tools="$sdk/build-tools/37.0.0"
output=app/build/outputs/apk/release
key=.signing/release.keystore
password=.signing/password
alias=speakersoundtools-release
[ -f "$key" ] && [ -f "$password" ] || {
    printf '%s\n' 'Restore the private release key and password under .signing/' >&2
    exit 1
}

version=$(python3 -c 'import json, sys; print(json.load(open(sys.argv[1]))["elements"][0]["versionName"])' "$output/output-metadata.json")
dist="dist/SpeakerSoundTools-$version-release.apk"
mkdir -p dist
stage=$(mktemp -d dist/.sign.XXXXXXXX)
trap 'if [ -f "$stage/aligned.apk" ]; then unlink "$stage/aligned.apk"; fi; if [ -f "$stage/signed.apk" ]; then unlink "$stage/signed.apk"; fi; rmdir "$stage"' EXIT
"$tools/zipalign" -P 16 -f 4 "$output/app-release-unsigned.apk" "$stage/aligned.apk"
"$tools/apksigner" sign --ks "$key" --ks-key-alias "$alias" --ks-pass "file:$password" \
    --debuggable-apk-permitted false \
    --v1-signing-enabled false --v2-signing-enabled true --v3-signing-enabled true --v4-signing-enabled false \
    --out "$stage/signed.apk" "$stage/aligned.apk"
"$tools/apksigner" verify --min-sdk-version 36 --verbose --print-certs "$stage/signed.apk"
"$tools/zipalign" -c -P 16 4 "$stage/signed.apk"
mv "$stage/signed.apk" "$dist"
printf 'Signed APK: %s\n' "$dist"
