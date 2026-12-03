#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
: "${ANDROID_SDK_ROOT:?Set ANDROID_SDK_ROOT to an Android SDK with API 36, Build Tools 36.0.0 and NDK r28c}"
: "${JAVA_HOME:?Set JAVA_HOME to JDK 21}"
export PATH="$JAVA_HOME/bin:$PATH"
platform="$ANDROID_SDK_ROOT/platforms/android-36/android.jar"
tools="${RICO_BUILD_TOOLS:-$ANDROID_SDK_ROOT/build-tools/36.0.0}"
ndk="${RICO_NDK:-$ANDROID_SDK_ROOT/ndk/28.2.13676358}"
host="${RICO_NDK_HOST:-linux-x86_64}"
bin="$ndk/toolchains/llvm/prebuilt/$host/bin"
out="build"
mkdir -p "$out"
work=$(mktemp -d "$out/work.XXXXXX")
trap 'rm -rf "$work"' EXIT
mkdir -p "$work/classes" "$work/dex"
"$tools/aapt2" compile --dir app/res -o "$work/resources.zip"
link_options=()
if [[ "${RICO_DEBUG:-0}" == 1 ]]; then link_options+=(--debug-mode); fi
"$tools/aapt2" link -I "$platform" --manifest app/AndroidManifest.xml -A app/assets "${link_options[@]}" \
    -o "$work/app.apk" "$work/resources.zip"
mapfile -t java_files < <(find app/src -name '*.java' | LC_ALL=C sort)
javac --release 11 -classpath "$platform" -d "$work/classes" "${java_files[@]}"
jar --create --file "$work/classes.jar" -C "$work/classes" .
"$tools/d8" --release --min-api 28 --lib "$platform" --output "$work/dex" "$work/classes.jar"
read -r -a architectures <<< "${RICO_ABIS:-arm64-v8a}"
for abi in "${architectures[@]}"; do
    case "$abi" in
        arm64-v8a) triple=aarch64-linux-android ;;
        x86_64) triple=x86_64-linux-android ;;
        *) echo "Unsupported ABI $abi" >&2; exit 1 ;;
    esac
    mkdir -p "$work/dex/lib/$abi"
    scripts/build-neural.sh "$abi" "$work/dex/lib/$abi/librico_synth.so"
    "$bin/${triple}28-clang" -std=c11 -O2 -fPIC -shared -Wall -Wextra -Werror \
        -Wl,-z,max-page-size=16384 app/native/probe.c -laaudio -o "$work/dex/lib/$abi/librico_probe.so"
done
(cd "$work/dex" && jar --create --no-manifest --file ../payload.zip classes.dex lib)
# Keep native libraries uncompressed in the final ZIP so Android can directly map them.
python3 - "$work/app.apk" "$work/payload.zip" <<'PY'
import sys, zipfile
with zipfile.ZipFile(sys.argv[1], 'a') as apk, zipfile.ZipFile(sys.argv[2]) as payload:
    for name in sorted(payload.namelist()):
        if not name.endswith('/'):
            entry = zipfile.ZipInfo(name, date_time=(1980, 1, 1, 0, 0, 0))
            apk.writestr(entry, payload.read(name), compress_type=zipfile.ZIP_STORED)
PY
"$tools/zipalign" -P 16 -f 4 "$work/app.apk" "$work/aligned.apk"
key="${RICO_KEYSTORE:-$out/development.p12}"
if [[ -z "${RICO_KEYSTORE:-}" ]]; then
    if [[ ! -f "$key" ]]; then
        keytool -genkeypair -storetype PKCS12 -keystore "$key" -storepass android \
            -alias rico-dev -keyalg RSA -keysize 2048 -validity 3650 -dname 'CN=RICO Music Studio Development'
    fi
    RICO_KEY_ALIAS=rico-dev RICO_STORE_PASSWORD=android
fi
export RICO_STORE_PASSWORD
result="${RICO_APK:-$out/rico-music-studio.apk}"
"$tools/apksigner" sign --ks "$key" --ks-key-alias "${RICO_KEY_ALIAS:?Set signing key alias}" \
    --ks-pass env:RICO_STORE_PASSWORD --v4-signing-enabled false --out "$work/signed.apk" "$work/aligned.apk"
"$tools/apksigner" verify -v "$work/signed.apk"
"$tools/zipalign" -c -P 16 4 "$work/signed.apk"
mv "$work/signed.apk" "$result"
sha256sum "$result"
