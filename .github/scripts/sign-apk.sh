#!/usr/bin/env bash
# Signs the unsigned release APK and prints the SHA-256 of the certificate that
# Android 11 and newer will see. Run by the approved release job, and by
# test-signing.sh with throwaway keys.
# Usage: ANDROID_*=... .github/scripts/sign-apk.sh <unsigned.apk> <signed.apk>
set -euo pipefail

IN=$1
OUT=$2
TOOLS="${ANDROID_HOME:?}/build-tools/${BUILD_TOOLS:-36.0.0}"
for name in ANDROID_KEYSTORE_BASE64 ANDROID_KEYSTORE_PASSWORD ANDROID_KEY_ALIAS ANDROID_KEY_PASSWORD; do
  test -n "${!name:-}" || { echo "Missing $name" >&2; exit 1; }
done
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT
(umask 077 && printf '%s' "$ANDROID_KEYSTORE_BASE64" | base64 --decode >"$WORK/key.jks")
"$TOOLS/zipalign" -f -p 4 "$IN" "$WORK/aligned.apk"
"$TOOLS/apksigner" sign --ks "$WORK/key.jks" --ks-key-alias "$ANDROID_KEY_ALIAS" \
  --ks-pass env:ANDROID_KEYSTORE_PASSWORD --key-pass env:ANDROID_KEY_PASSWORD \
  --v4-signing-enabled false --out "$WORK/signed.apk" "$WORK/aligned.apk"
"$TOOLS/apksigner" verify --min-sdk-version 30 --print-certs "$WORK/signed.apk" >"$WORK/certs.txt"
CERT=$(sed -n 's/.*certificate SHA-256 digest: *//p' "$WORK/certs.txt" | sort -u)
if ! [[ "$CERT" =~ ^[0-9a-f]{64}$ ]]; then
  echo "Expected exactly one signing certificate, got:" >&2
  cat "$WORK/certs.txt" >&2
  exit 1
fi
mv "$WORK/signed.apk" "$OUT"
echo "$CERT"
