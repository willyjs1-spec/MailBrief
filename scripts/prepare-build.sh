#!/usr/bin/env bash
# Shared CI setup: signing key + Azure/MSAL config. Writes env vars to $GITHUB_ENV.
set -euo pipefail
ALIAS="${KEY_ALIAS:-mailbrief}"
if [ -n "${KEYSTORE_BASE64:-}" ]; then
  echo "$KEYSTORE_BASE64" | base64 -d > "$RUNNER_TEMP/mailbrief.jks"
  PASS="$KEYSTORE_PASSWORD"
else
  # Fixed development key committed in the repo: the signature hash stays the same on every build.
  cp keystore/mailbrief-dev.jks "$RUNNER_TEMP/mailbrief.jks"
  PASS="mailbrief-dev"; ALIAS="mailbrief"
fi
echo "::add-mask::$PASS"
HASH=$(keytool -exportcert -alias "$ALIAS" -keystore "$RUNNER_TEMP/mailbrief.jks" -storepass "$PASS" | openssl sha1 -binary | openssl base64)
{
  echo "MAILBRIEF_KEYSTORE=$RUNNER_TEMP/mailbrief.jks"
  echo "MAILBRIEF_KEYSTORE_PASSWORD=$PASS"
  echo "MAILBRIEF_KEY_ALIAS=$ALIAS"
  echo "SIG_HASH=$HASH"
} >> "$GITHUB_ENV"

ENC=$(python3 -c "import urllib.parse,sys;print(urllib.parse.quote(sys.argv[1],safe=''))" "$HASH")
sed -i "s#YOUR_AZURE_APP_CLIENT_ID#${AZURE_CLIENT_ID:-YOUR_AZURE_APP_CLIENT_ID}#; s#YOUR_TENANT_ID#${AZURE_TENANT_ID:-YOUR_TENANT_ID}#; s#SIGNATURE_HASH_URL_ENCODED#$ENC#" app/src/main/res/raw/auth_config.json
echo "Signature hash: $HASH"
