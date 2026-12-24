#!/usr/bin/env bash
# Signs the unsigned release APK and prints the SHA-256 of the certificate that
# Android 11 and newer will see. Run by the approved release job, and by
# test-signing.sh with throwaway keys.
# Usage: ANDROID_*=... .github/scripts/sign-apk.sh <unsigned.apk> <signed.apk>
#
# With a new key that takes over from an old one (docs/RELEASE.md), also give the
# committed lineage file and the four ANDROID_OLD_* values. Both or neither.
set -euo pipefail

IN=$1
OUT=$2
LINEAGE=${LINEAGE:-release/signing-lineage}
TOOLS="${ANDROID_HOME:?}/build-tools/${BUILD_TOOLS:-36.0.0}"
for name in ANDROID_KEYSTORE_BASE64 ANDROID_KEYSTORE_PASSWORD ANDROID_KEY_ALIAS ANDROID_KEY_PASSWORD; do
  test -n "${!name:-}" || { echo "Missing $name" >&2; exit 1; }
done
OLD=0
for name in ANDROID_OLD_KEYSTORE_BASE64 ANDROID_OLD_KEYSTORE_PASSWORD ANDROID_OLD_KEY_ALIAS ANDROID_OLD_KEY_PASSWORD; do
  if [ -n "${!name:-}" ]; then OLD=$((OLD + 1)); fi
done
if [ -f "$LINEAGE" ]; then
  test "$OLD" = 4 || { echo "There is a lineage file, so all four ANDROID_OLD_* secrets are needed" >&2; exit 1; }
else
  test "$OLD" = 0 || { echo "ANDROID_OLD_* secrets are set, but $LINEAGE is not committed" >&2; exit 1; }
fi

WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT
(umask 077 && printf '%s' "$ANDROID_KEYSTORE_BASE64" | base64 --decode >"$WORK/new.jks")
new=(--ks "$WORK/new.jks" --ks-key-alias "$ANDROID_KEY_ALIAS"
  --ks-pass env:ANDROID_KEYSTORE_PASSWORD --key-pass env:ANDROID_KEY_PASSWORD)
if [ "$OLD" = 4 ]; then
  (umask 077 && printf '%s' "$ANDROID_OLD_KEYSTORE_BASE64" | base64 --decode >"$WORK/old.jks")
  # The oldest signer comes first.
  signers=(--ks "$WORK/old.jks" --ks-key-alias "$ANDROID_OLD_KEY_ALIAS"
    --ks-pass env:ANDROID_OLD_KEYSTORE_PASSWORD --key-pass env:ANDROID_OLD_KEY_PASSWORD
    --next-signer "${new[@]}" --lineage "$LINEAGE" --rotation-min-sdk-version 28)
else
  signers=("${new[@]}")
fi
"$TOOLS/zipalign" -f -p 4 "$IN" "$WORK/aligned.apk"
"$TOOLS/apksigner" sign "${signers[@]}" --v4-signing-enabled false --out "$WORK/signed.apk" "$WORK/aligned.apk"
"$TOOLS/apksigner" verify --min-sdk-version 30 --print-certs "$WORK/signed.apk" >"$WORK/certs.txt"
CERT=$(sed -n 's/.*certificate SHA-256 digest: *//p' "$WORK/certs.txt" | sort -u)
if ! [[ "$CERT" =~ ^[0-9a-f]{64}$ ]]; then
  echo "Expected exactly one signing certificate, got:" >&2
  cat "$WORK/certs.txt" >&2
  exit 1
fi
mv "$WORK/signed.apk" "$OUT"
echo "$CERT"
