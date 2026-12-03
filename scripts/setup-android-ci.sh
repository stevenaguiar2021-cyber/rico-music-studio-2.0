#!/usr/bin/env bash
set -euo pipefail
: "${ANDROID_SDK_ROOT:?Set an empty CI SDK directory}"
case ${1:-full} in
    build-only) ;;
    full) : "${ANDROID_AVD_HOME:?Set a CI AVD directory}" ;;
    *) echo "Use build-only or full" >&2; exit 2 ;;
esac
mkdir -p "$ANDROID_SDK_ROOT"
downloads=$(mktemp -d)
trap 'rm -rf "$downloads"' EXIT

# Google Android SDK repository metadata pins these Linux packages.
# https://dl.google.com/android/repository/repository2-3.xml
# https://dl.google.com/android/repository/sys-img/android/sys-img2-3.xml
install_archive() {
    local path=$1 sha1=$2 destination=$3 archive
    archive="$downloads/${path##*/}"
    mkdir -p "$destination"
    curl --fail --silent --show-error --location --retry 2 --max-time 240 \
        "https://dl.google.com/android/repository/$path" --output "$archive"
    printf '%s  %s\n' "$sha1" "$archive" | sha1sum --check
    unzip -q "$archive" -d "$destination"
    rm "$archive"
}

install_archive platform-36_r02.zip 2c1a80dd4d9f7d0e6dd336ec603d9b5c55a6f576 "$ANDROID_SDK_ROOT/platforms"
install_archive build-tools_r36_linux.zip b0b6376977657e8ad9b969bacf4093601da2c6fb "$ANDROID_SDK_ROOT/build-tools"
mv "$ANDROID_SDK_ROOT/build-tools/android-16" "$ANDROID_SDK_ROOT/build-tools/36.0.0"
install_archive android-ndk-r28c-linux.zip a7b54a5de87fecd125a17d54f73c446199e72a64 "$ANDROID_SDK_ROOT"
mkdir -p "$ANDROID_SDK_ROOT/ndk"
mv "$ANDROID_SDK_ROOT/android-ndk-r28c" "$ANDROID_SDK_ROOT/ndk/28.2.13676358"
if [[ ${1:-full} == build-only ]]; then exit 0; fi
mkdir -p "$ANDROID_AVD_HOME/rico-ci.avd"
install_archive platform-tools_r37.0.3-linux.zip e1579b288a7ae4e9bc28dedec6a154d78b3c04ed "$ANDROID_SDK_ROOT"
install_archive emulator-linux_x64-16970787.zip 5f7314368fc6c05c937f6991bb4106214dc389e7 "$ANDROID_SDK_ROOT"
install_archive sys-img/android/x86_64-36_r02.zip 829c076e8ff448a336097ae25a355b495ba36e2c \
    "$ANDROID_SDK_ROOT/system-images/android-36/default"

cat > "$ANDROID_AVD_HOME/rico-ci.ini" <<AVD
avd.ini.encoding=UTF-8
path=$ANDROID_AVD_HOME/rico-ci.avd
target=android-36
AVD

cat > "$ANDROID_AVD_HOME/rico-ci.avd/config.ini" <<'AVD'
AvdId=rico-ci
abi.type=x86_64
hw.cpu.arch=x86_64
hw.cpu.ncore=2
hw.ramSize=3072
hw.lcd.width=1200
hw.lcd.height=1920
hw.lcd.density=240
hw.audioInput=yes
hw.audioOutput=yes
image.sysdir.1=system-images/android-36/default/x86_64/
tag.id=default
AVD
