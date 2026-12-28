#!/usr/bin/env bash
# Create the persistent personal release key used for `assembleRelease`.
# Both outputs are git-ignored. BACK THEM UP (password manager / encrypted backup):
# losing them means future builds cannot update the installed app in place.
set -euo pipefail
REPO="$(cd "$(dirname "$0")/.." && pwd)"
export JAVA_HOME="${JAVA_HOME:-$HOME/tools/jdk21}"
KEYTOOL="$JAVA_HOME/bin/keytool"
[ -x "$KEYTOOL" ] || KEYTOOL="$(command -v keytool)"

if [ -f "$REPO/keystore.properties" ] && [ -f "$REPO/keystore/offlinesearch.jks" ]; then
  echo "keystore already exists: $REPO/keystore/offlinesearch.jks"
  exit 0
fi

mkdir -p "$REPO/keystore"
PW="$(LC_ALL=C tr -dc 'A-Za-z0-9' </dev/urandom | head -c 32 || true)"
[ -n "$PW" ] || PW="$(date +%s)$RANDOM$RANDOM"

"$KEYTOOL" -genkeypair -v \
  -keystore "$REPO/keystore/offlinesearch.jks" \
  -storetype PKCS12 -alias offlinesearch \
  -keyalg RSA -keysize 3072 -validity 10000 \
  -storepass "$PW" -keypass "$PW" \
  -dname "CN=Offline Search, O=Personal, C=DE" >/dev/null

umask 077
cat > "$REPO/keystore.properties" <<PROPS
storeFile=keystore/offlinesearch.jks
storePassword=$PW
keyAlias=offlinesearch
keyPassword=$PW
PROPS

echo "created:"
echo "  $REPO/keystore/offlinesearch.jks"
echo "  $REPO/keystore.properties  (password inside — keep private, back both up)"
