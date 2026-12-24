#!/usr/bin/env bash
# Rehearses signing with a key made on the spot, and the cases that have to be
# refused. Changes nothing in the repository.
# Usage: .github/scripts/test-signing.sh <unsigned release apk>
set -euo pipefail

APK=$(realpath "$1")
cd "$(dirname "$0")/../.."
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT
for k in ours other; do
  keytool -genkeypair -keystore "$WORK/$k.jks" -storetype PKCS12 -storepass rehearsal -keypass rehearsal \
    -alias "$k" -keyalg RSA -keysize 3072 -validity 2 -dname "CN=rehearsal $k" 2>/dev/null
done
print() { keytool -list -v -keystore "$WORK/$1.jks" -storepass rehearsal | sed -n 's/.*SHA256: //p' | tr -d ':' | tr 'A-F' 'a-f'; }
export ANDROID_KEYSTORE_BASE64 ANDROID_KEYSTORE_PASSWORD=rehearsal ANDROID_KEY_ALIAS=ours ANDROID_KEY_PASSWORD=rehearsal
ANDROID_KEYSTORE_BASE64=$(base64 -w0 "$WORK/ours.jks")
expect() { test "$1" = "$2" || { echo "FAILED: $3: got $1, expected $2" >&2; exit 1; }; echo "ok: $3"; }
refused() { if "${@:2}" >/dev/null 2>&1; then echo "FAILED: $1 was not refused" >&2; exit 1; fi; echo "ok: refused $1"; }

expect "$(.github/scripts/sign-apk.sh "$APK" "$WORK/signed.apk")" "$(print ours)" "signed with the one key"
refused "a wrong password" env ANDROID_KEYSTORE_PASSWORD=wrong .github/scripts/sign-apk.sh "$APK" "$WORK/x.apk"
refused "a missing key" env ANDROID_KEYSTORE_BASE64= .github/scripts/sign-apk.sh "$APK" "$WORK/x.apk"

.github/scripts/check-certificate.sh "" "$(print ours)"
.github/scripts/check-certificate.sh "$(print ours)" "$(print ours)"
echo "ok: the first release and the same key pass"
refused "another key" .github/scripts/check-certificate.sh "$(print ours)" "$(print other)"
