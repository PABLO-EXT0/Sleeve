#!/usr/bin/env bash
# Rehearses signing with keys made on the spot: without a lineage, with a new key
# taking over from an old one, and the cases that have to be refused. Changes
# nothing in the repository.
# Usage: .github/scripts/test-signing.sh <unsigned release apk>
set -euo pipefail

APK=$(realpath "$1")
cd "$(dirname "$0")/../.."
TOOLS="${ANDROID_HOME:?}/build-tools/${BUILD_TOOLS:-36.0.0}"
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT
for k in old new; do
  keytool -genkeypair -keystore "$WORK/$k.jks" -storetype PKCS12 -storepass rehearsal -keypass rehearsal \
    -alias "$k" -keyalg RSA -keysize 3072 -validity 2 -dname "CN=rehearsal $k" 2>/dev/null
done
print() { keytool -list -v -keystore "$WORK/$1.jks" -storepass rehearsal | sed -n 's/.*SHA256: //p' | tr -d ':' | tr 'A-F' 'a-f'; }
export ANDROID_KEYSTORE_BASE64 ANDROID_KEYSTORE_PASSWORD=rehearsal ANDROID_KEY_ALIAS ANDROID_KEY_PASSWORD=rehearsal
new() { ANDROID_KEYSTORE_BASE64=$(base64 -w0 "$WORK/$1.jks") ANDROID_KEY_ALIAS=$1; }
withOld() {
  ANDROID_OLD_KEYSTORE_BASE64=$(base64 -w0 "$WORK/old.jks") ANDROID_OLD_KEYSTORE_PASSWORD=rehearsal \
    ANDROID_OLD_KEY_ALIAS=old ANDROID_OLD_KEY_PASSWORD=rehearsal "$@"
}
expect() { test "$1" = "$2" || { echo "FAILED: $3: got $1, expected $2" >&2; exit 1; }; echo "ok: $3"; }
refused() { if "${@:2}" >/dev/null 2>&1; then echo "FAILED: $1 was not refused" >&2; exit 1; fi; echo "ok: refused $1"; }

export LINEAGE="$WORK/signing-lineage"
new old
expect "$(.github/scripts/sign-apk.sh "$APK" "$WORK/first.apk")" "$(print old)" "no lineage, one key"
refused "old secrets without a lineage" withOld .github/scripts/sign-apk.sh "$APK" "$WORK/x.apk"

"$TOOLS/apksigner" rotate --out "$LINEAGE" \
  --old-signer --ks "$WORK/old.jks" --ks-key-alias old --ks-pass pass:rehearsal --key-pass pass:rehearsal \
  --new-signer --ks "$WORK/new.jks" --ks-key-alias new --ks-pass pass:rehearsal --key-pass pass:rehearsal
new new
expect "$(withOld .github/scripts/sign-apk.sh "$APK" "$WORK/rotated.apk")" "$(print new)" "rotated: Android 11 sees the new key"
"$TOOLS/apksigner" verify --min-sdk-version 30 "$WORK/rotated.apk"
"$TOOLS/apksigner" verify --min-sdk-version 30 -v "$WORK/rotated.apk" >"$WORK/verify.txt"
grep -qF "Verified using v3 scheme (APK Signature Scheme v3): true" "$WORK/verify.txt"
# Android before 9 reads the v2 signature, which stays with the old key.
"$TOOLS/apksigner" verify --min-sdk-version 24 --max-sdk-version 27 --print-certs "$WORK/rotated.apk" >"$WORK/older.txt" 2>/dev/null
grep -qF "$(print old)" "$WORK/older.txt"
echo "ok: rotated: v3 for the new key, and v2 still from the old one"
"$TOOLS/apksigner" lineage --in "$WORK/rotated.apk" --print-certs >"$WORK/history.txt"
expect "$(sed -n 's/.*SHA-256 digest: *//p' "$WORK/history.txt" | tr '\n' ' ')" "$(print old) $(print new) " "the APK carries the hand-over"
refused "a lineage without the old secrets" .github/scripts/sign-apk.sh "$APK" "$WORK/x.apk"

.github/scripts/check-certificate.sh "" "$(print new)"
.github/scripts/check-certificate.sh "$(print new)" "$(print new)"
.github/scripts/check-certificate.sh "$(print old)" "$(print new)"
echo "ok: the first release, the same key and a hand-over pass"
refused "going back to the old key" .github/scripts/check-certificate.sh "$(print new)" "$(print old)"
rm "$LINEAGE"
refused "another key without a lineage" .github/scripts/check-certificate.sh "$(print old)" "$(print new)"
