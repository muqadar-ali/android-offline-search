#!/usr/bin/env bash
# Fails if the built APK requests INTERNET (or any network permission).
set -euo pipefail
APK="${1:-$(dirname "$0")/../app/build/outputs/apk/release/app-release.apk}"
AAPT="${ANDROID_HOME:-$HOME/tools/android-sdk}/build-tools/35.0.0/aapt"
[ -x "$AAPT" ] || AAPT="$(command -v aapt)"
PERMS="$("$AAPT" dump permissions "$APK")"
if echo "$PERMS" | grep -q "android.permission.INTERNET"; then
  echo "FAIL: APK requests INTERNET"; echo "$PERMS"; exit 1
fi
if echo "$PERMS" | grep -q "ACCESS_NETWORK_STATE"; then
  echo "FAIL: APK requests ACCESS_NETWORK_STATE"; echo "$PERMS"; exit 1
fi
echo "OK: no INTERNET / network permissions in $APK"
echo "$PERMS" | grep "uses-permission" | sed 's/^/  /'
