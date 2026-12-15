#!/bin/sh
# Lokální podepsaný release APK a (volitelně) instalace přes adb: ./deploy.sh [--install]
set -e
cd "$(dirname "$0")"
set -a; . "$HOME/.lria-signing/signing.env"; set +a
: "${JAVA_HOME:=/opt/homebrew/opt/openjdk@17}"; : "${ANDROID_HOME:=/opt/homebrew/share/android-commandlinetools}"
export JAVA_HOME ANDROID_HOME
./gradlew test assembleRelease -q
APK=$(ls app/build/outputs/lria/lria_*.apk | tail -1)
shasum -a 256 "$APK"
[ "$1" = "--install" ] && adb install -r "$APK"
exit 0
