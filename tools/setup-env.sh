#!/usr/bin/env bash
# Install and verify the toolchain used by this repo: JDK 21 + Gradle 8.14.3 + Android SDK 35.
# No Homebrew dependency; every download is resumable and retried (slow/flaky networks).
# Exits non-zero if any required piece is missing — never reports success on a partial setup.
#
#   tools/setup-env.sh
#
# Layout: ~/tools/{jdk21,gradle-8.14.3,android-sdk}; writes local.properties in the repo root.
set -euo pipefail

REPO="$(cd "$(dirname "$0")/.." && pwd)"
TOOLS="${TOOLS_DIR:-$HOME/tools}"
SDK="$TOOLS/android-sdk"
JDK="$TOOLS/jdk21"
GRADLE="$TOOLS/gradle-8.14.3"
CMDTOOLS="$SDK/cmdline-tools/latest/bin/sdkmanager"

mkdir -p "$TOOLS"

dl() {
  local url="$1" out="$2"
  for i in $(seq 1 60); do
    if curl --http1.1 -C - -sS --connect-timeout 15 --speed-time 40 --speed-limit 2048 -L -o "$out" "$url"; then
      return 0
    fi
    echo "  retry $i: $(basename "$out")" >&2
    sleep 2
  done
  echo "ERROR: download failed: $url" >&2
  return 1
}

if [ ! -x "$JDK/bin/java" ]; then
  echo "== JDK 21 (Temurin)"
  dl "https://api.adoptium.net/v3/binary/latest/21/ga/mac/aarch64/jdk/hotspot/normal/eclipse" "$TOOLS/jdk21.tar.gz"
  rm -rf "$JDK" && mkdir -p "$JDK"
  tar -xzf "$TOOLS/jdk21.tar.gz" -C "$JDK" --strip-components=3
fi

if [ ! -x "$GRADLE/bin/gradle" ]; then
  echo "== Gradle 8.14.3"
  dl "https://services.gradle.org/distributions/gradle-8.14.3-bin.zip" "$TOOLS/gradle.zip"
  unzip -q -o "$TOOLS/gradle.zip" -d "$TOOLS"
fi

if [ ! -x "$CMDTOOLS" ]; then
  echo "== Android command line tools"
  dl "https://dl.google.com/android/repository/commandlinetools-mac_arm64-17093898_latest.zip" "$TOOLS/cmdtools.zip"
  mkdir -p "$SDK/cmdline-tools/latest"
  unzip -q -o "$TOOLS/cmdtools.zip" -d "$SDK/cmdline-tools/latest"
  if [ -d "$SDK/cmdline-tools/latest/cmdline-tools" ]; then
    mv "$SDK/cmdline-tools/latest/cmdline-tools"/* "$SDK/cmdline-tools/latest/"
    rmdir "$SDK/cmdline-tools/latest/cmdline-tools"
  fi
fi

export JAVA_HOME="$JDK"
export ANDROID_HOME="$SDK"
export PATH="$JAVA_HOME/bin:$SDK/cmdline-tools/latest/bin:$SDK/platform-tools:$PATH"

[ -x "$CMDTOOLS" ] || { echo "ERROR: sdkmanager missing at $CMDTOOLS" >&2; exit 1; }
yes | "$CMDTOOLS" --licenses >/dev/null 2>&1 || true

sdk_ok=0
for i in 1 2 3 4 5; do
  if "$CMDTOOLS" "platform-tools" "platforms;android-35" "build-tools;35.0.0"; then
    sdk_ok=1
    break
  fi
  echo "  sdkmanager retry $i" >&2
  sleep 3
done
[ "$sdk_ok" = 1 ] || { echo "ERROR: sdkmanager could not install platform-tools/platforms;android-35/build-tools;35.0.0" >&2; exit 1; }

# Verify every required piece before claiming success.
fail=0
[ -x "$JDK/bin/java" ] || { echo "ERROR: missing $JDK/bin/java" >&2; fail=1; }
[ -x "$GRADLE/bin/gradle" ] || { echo "ERROR: missing $GRADLE/bin/gradle" >&2; fail=1; }
[ -x "$CMDTOOLS" ] || { echo "ERROR: missing $CMDTOOLS" >&2; fail=1; }
[ -x "$SDK/platform-tools/adb" ] || { echo "ERROR: missing platform-tools/adb" >&2; fail=1; }
[ -d "$SDK/platforms/android-35" ] || { echo "ERROR: missing platforms/android-35" >&2; fail=1; }
[ -d "$SDK/build-tools/35.0.0" ] || { echo "ERROR: missing build-tools/35.0.0" >&2; fail=1; }
[ "$fail" = 0 ] || { echo "toolchain incomplete — see errors above" >&2; exit 1; }

echo "sdk.dir=$SDK" > "$REPO/local.properties"
echo "JAVA_HOME=$JAVA_HOME"
echo "ANDROID_HOME=$ANDROID_HOME"
echo "local.properties: sdk.dir=$SDK"
echo "ok — toolchain verified (jdk21, gradle 8.14.3, android-35, build-tools 35.0.0)"
