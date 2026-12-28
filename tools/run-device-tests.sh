#!/usr/bin/env bash
# Run the instrumentation suite on the connected phone.
# HyperOS rejects Gradle/ddmlib install sessions (INSTALL_FAILED_USER_RESTRICTED); plain
# `adb install` works, so we install both APKs ourselves and invoke the runner directly.
set -euo pipefail
REPO="$(cd "$(dirname "$0")/.." && pwd)"
export JAVA_HOME="${JAVA_HOME:-$HOME/tools/jdk21}"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/tools/android-sdk}"
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$PATH"
GRADLE_BIN="${GRADLE_BIN:-$HOME/tools/gradle-8.14.3/bin/gradle}"
cd "$REPO"
if [ -x ./gradlew ]; then GRADLE=./gradlew; else GRADLE="$GRADLE_BIN"; fi

"$GRADLE" :app:assembleDebug :app:assembleDebugAndroidTest "$@"
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w -e class 'io.github.muqadarali.offlinesearch.data.SearchIndexTest,io.github.muqadarali.offlinesearch.data.SearchLatencyTest,io.github.muqadarali.offlinesearch.index.IndexerRenameTest,io.github.muqadarali.offlinesearch.index.TextExtractInstrumentedTest,io.github.muqadarali.offlinesearch.index.ViewerInstrumentedTest' \
  io.github.muqadarali.offlinesearch.test/androidx.test.runner.AndroidJUnitRunner
