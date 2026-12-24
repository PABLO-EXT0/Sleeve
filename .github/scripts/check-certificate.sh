#!/usr/bin/env bash
# An installed Sleeve only takes updates from its own key, or from a key that the
# old one handed over to. So a release must not quietly change the certificate.
# Usage: .github/scripts/check-certificate.sh <certificate of the last release, or empty> <new certificate>
set -euo pipefail

BEFORE=$1
NOW=$2
LINEAGE=${LINEAGE:-release/signing-lineage}
TOOLS="${ANDROID_HOME:?}/build-tools/${BUILD_TOOLS:-36.0.0}"
if [ -z "$BEFORE" ] || [ "$BEFORE" = "$NOW" ]; then exit 0; fi
if [ -f "$LINEAGE" ]; then
  KNOWN=$("$TOOLS/apksigner" lineage --in "$LINEAGE" --print-certs |
    sed -n 's/.*certificate SHA-256 digest: *//p')
  if grep -qxF "$BEFORE" <<<"$KNOWN" && [ "$(tail -n 1 <<<"$KNOWN")" = "$NOW" ]; then exit 0; fi
fi
echo "::error::The last release was signed with $BEFORE and this one with $NOW. Installed copies could not update (docs/RELEASE.md)." >&2
exit 1
