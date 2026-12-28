#!/usr/bin/env bash
# Build the signed release APK, install it on the connected phone and apply the adb-side
# grants. Verified against Xiaomi 14 (HyperOS 4 / Android 17).
#
# HyperOS notes:
#  - `pm grant <runtime permission>` is rejected for the shell user, so media permissions
#    are granted once in the app UI (or the all-files appop below already makes the app work).
#  - Gradle's ddmlib install session is rejected (INSTALL_FAILED_USER_RESTRICTED);
#    plain `adb install` works, which is what this script uses.
set -euo pipefail
REPO="$(cd "$(dirname "$0")/.." && pwd)"
PKG="io.github.muqadarali.offlinesearch"
export JAVA_HOME="${JAVA_HOME:-$HOME/tools/jdk21}"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/tools/android-sdk}"
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$PATH"
GRADLE_BIN="${GRADLE_BIN:-$HOME/tools/gradle-8.14.3/bin/gradle}"
cd "$REPO"
[ -f keystore.properties ] || tools/gen-keystore.sh
if [ -x ./gradlew ]; then GRADLE=./gradlew; else GRADLE="$GRADLE_BIN"; fi
"$GRADLE" :app:assembleRelease
APK="app/build/outputs/apk/release/app-release.apk"
[ -f "$APK" ] || { echo "APK not found: $APK"; exit 1; }

adb wait-for-device
adb install -r "$APK"
adb shell appops set "$PKG" MANAGE_EXTERNAL_STORAGE allow
adb shell dumpsys deviceidle whitelist +"$PKG" >/dev/null 2>&1 || true

cat <<'TXT'

Installed. One-time setup on the phone:
  1. Open Offline Search, tap "Photos & videos" (or "All files") if the permission card is shown.
  2. Settings > Apps > Offline Search > Autostart = ON
  3. Settings > Apps > Offline Search > Battery saver = No restrictions
Bulk OCR/PDF text runs while charging by default (toggle in the app's settings).
TXT
