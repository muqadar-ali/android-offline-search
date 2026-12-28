#!/usr/bin/env bash
# One-shot verification used by agents: build both variants, run JVM tests, compile
# device tests, and prove the APK requests no network permission.
set -euo pipefail
REPO="$(cd "$(dirname "$0")/.." && pwd)"
export JAVA_HOME="${JAVA_HOME:-$HOME/tools/jdk21}"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/tools/android-sdk}"
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$PATH"
GRADLE_BIN="${GRADLE_BIN:-$HOME/tools/gradle-8.14.3/bin/gradle}"
cd "$REPO"
if [ -x ./gradlew ]; then GRADLE=./gradlew; else GRADLE="$GRADLE_BIN"; fi
"$GRADLE" :app:assembleDebug :app:testDebugUnitTest :app:assembleRelease :app:assembleDebugAndroidTest
"$REPO/tools/verify-offline.sh" "$REPO/app/build/outputs/apk/release/app-release.apk"
"$REPO/tools/check-docs.sh"
ls -la "$REPO/app/build/outputs/apk/release/app-release.apk"
