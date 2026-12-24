#!/usr/bin/env bash
# An installed Sleeve only takes updates signed with its own key. So a release
# must not quietly change the certificate.
# Usage: .github/scripts/check-certificate.sh <certificate of the last release, or empty> <new certificate>
set -euo pipefail

BEFORE=$1
NOW=$2
if [ -z "$BEFORE" ] || [ "$BEFORE" = "$NOW" ]; then exit 0; fi
echo "::error::The last release was signed with $BEFORE and this one with $NOW. Installed copies could not update (docs/RELEASE.md)." >&2
exit 1
