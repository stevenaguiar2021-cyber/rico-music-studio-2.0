#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
: "${ANDROID_SDK_ROOT:?Set ANDROID_SDK_ROOT}"
: "${JAVA_HOME:?Set JAVA_HOME to JDK 21}"
export PATH="$JAVA_HOME/bin:$PATH"
adb="$ANDROID_SDK_ROOT/platform-tools/adb"
platform="$ANDROID_SDK_ROOT/platforms/android-36/android.jar"
tools="${RICO_BUILD_TOOLS:-$ANDROID_SDK_ROOT/build-tools/36.0.0}"
mkdir -p build
work=$(mktemp -d build/project-test.XXXXXX)
trap 'rm -rf "$work"' EXIT
mkdir -p "$work/classes" "$work/dex"
javac --release 11 -classpath "$platform" -d "$work/classes" \
    app/src/sonic/Sonic.java app/src/studio/rico/{Audio,Project,ProjectArchive,SavedItems,FinishingFlac}.java tests/AndroidProjectTest.java tests/FinishingFlacTest.java
jar --create --file "$work/classes.jar" -C "$work/classes" .
"$tools/d8" --release --min-api 28 --lib "$platform" --output "$work/dex" "$work/classes.jar"
device_dir=$("$adb" shell 'mktemp -d /data/local/tmp/rico-test.XXXXXX' | tr -d '\r')
if [[ ! "$device_dir" =~ ^/data/local/tmp/rico-test\.[A-Za-z0-9]+$ ]]; then
    echo "Could not create the Android test directory." >&2
    exit 1
fi
trap '"$adb" shell rm -rf "$device_dir"; rm -rf "$work"' EXIT
"$adb" push "$work/dex/classes.dex" "$device_dir/test.dex"
"$adb" shell dalvikvm -cp "$device_dir/test.dex" studio.rico.AndroidProjectTest "$device_dir"
"$adb" pull "$device_dir/android-mix.wav" build/android-project-fixture.wav
# MediaCodec and SystemClock require native Android framework registration.
"$adb" shell chmod 444 "$device_dir/test.dex"
"$adb" shell "CLASSPATH=$device_dir/test.dex app_process /system/bin studio.rico.FinishingFlacTest $device_dir"
