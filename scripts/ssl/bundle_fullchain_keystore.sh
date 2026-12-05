#!/usr/bin/env bash
# ==============================================================================
# Script: bundle_fullchain_keystore.sh
# Purpose: Packages full SSL certificate chain into PKCS12 (.p12) for Spring Boot.
# Eliminates Android's "Trust anchor for certification path not found" error.
# ==============================================================================

set -euo pipefail

if [ "$#" -lt 3 ]; then
    echo "Usage: $0 <leaf_cert.pem> <intermediate_ca.pem> <privkey.pem> [root_ca.pem] [output.p12]"
    echo "Example: $0 cert.pem chain.pem privkey.pem root.pem keystore.p12"
    exit 1
fi

LEAF_CERT="$1"
INTERMEDIATE="$2"
PRIVKEY="$3"
ROOT_CA="${4:-}"
OUTPUT_P12="${5:-keystore.p12}"

FULLCHAIN_TMP="fullchain.tmp.pem"

echo "==> Step 1: Combining certificates in hierarchical order..."
if [ -n "$ROOT_CA" ] && [ -f "$ROOT_CA" ]; then
    cat "$LEAF_CERT" "$INTERMEDIATE" "$ROOT_CA" > "$FULLCHAIN_TMP"
else
    cat "$LEAF_CERT" "$INTERMEDIATE" > "$FULLCHAIN_TMP"
fi

echo "==> Step 2: Packaging into PKCS12 keystore ($OUTPUT_P12)..."
openssl pkcs12 -export \
    -in "$FULLCHAIN_TMP" \
    -inkey "$PRIVKEY" \
    -out "$OUTPUT_P12" \
    -name "lithoq"

rm -f "$FULLCHAIN_TMP"

echo "==> SUCCESS! Created $OUTPUT_P12 with full certificate chain."
echo "==> Place this in your Spring Boot src/main/resources/ directory."
