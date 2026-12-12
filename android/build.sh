#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")"

if [[ -z "${JAVA_HOME:-}" && -d /opt/homebrew/opt/openjdk@21 ]]; then
  export JAVA_HOME=/opt/homebrew/opt/openjdk@21
  export PATH="$JAVA_HOME/bin:$PATH"
elif [[ -d "$HOME/.local/opt/jdk-21" ]]; then
  export JAVA_HOME="$HOME/.local/opt/jdk-21"
  export PATH="$JAVA_HOME/bin:$PATH"
fi

if [[ -z "${ANDROID_HOME:-}" && -d "$HOME/Android/Sdk" ]]; then
  export ANDROID_HOME="$HOME/Android/Sdk"
elif [[ -z "${ANDROID_HOME:-}" && -d "$HOME/Library/Android/sdk" ]]; then
  export ANDROID_HOME="$HOME/Library/Android/sdk"
fi

LOCAL_GRADLE="$HOME/.local/opt/gradle-8.11.1/bin/gradle"
if [[ -x "$LOCAL_GRADLE" ]]; then
  GRADLE_CMD="$LOCAL_GRADLE"
elif [[ -x "./gradlew" ]]; then
  GRADLE_CMD="./gradlew"
else
  echo "Neither $LOCAL_GRADLE nor ./gradlew found." >&2
  exit 1
fi

VERSION_NAME="$(grep -E 'versionName\s*=' app/build.gradle.kts | head -n 1 | sed -E 's/.*"([^"]+)".*/\1/')"
VERSION_NAME="${VERSION_NAME:-0.1.0}"

cmd="${1:-help}"
case "$cmd" in
  test)
    "$GRADLE_CMD" :app:testDebugUnitTest
    ;;
  debug)
    "$GRADLE_CMD" :app:assembleDebug
    echo "Debug APK: $(pwd)/app/build/outputs/apk/debug/app-debug.apk"
    ;;
  release)
    "$GRADLE_CMD" :app:assembleRelease
    mkdir -p dist
    OUT_APK="dist/Pingset-${VERSION_NAME}.apk"
    if [[ -f "app/build/outputs/apk/release/app-release.apk" ]]; then
      cp "app/build/outputs/apk/release/app-release.apk" "$OUT_APK"
    else
      echo "Signed release APK not found (is keystore/keystore.properties present?)" >&2
      exit 1
    fi
    APKSIGNER="$(ls -d "${ANDROID_HOME:-$HOME/Android/Sdk}"/build-tools/*/apksigner 2>/dev/null | sort -V | tail -n 1)"
    "$APKSIGNER" verify --verbose --print-certs "$OUT_APK" | grep -v "SHA-1\|SHA-256" | head -n 8 || true
    echo "Release APK: $(pwd)/$OUT_APK ($(du -h "$OUT_APK" | cut -f1))"
    ;;
  *)
    echo "Usage: $0 {test|debug|release}" >&2
    exit 1
    ;;
esac
