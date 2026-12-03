#!/usr/bin/env bash
# Build only the local CPU synthesizer from two verified, immutable source archives.
set -euo pipefail
shopt -s inherit_errexit
abi=${1:?Android ABI}
destination=${2:?output native executable}
cache=${RICO_NATIVE_CACHE:-$PWD/build/native}
mkdir -p "$cache"
source_tree() {
    local name=$1 repo=$2 commit=$3 hash=$4
    if [[ ! -d "$cache/$name-$commit" ]]; then
        local archive="$cache/$name.tar.gz"
        if [[ ! -f "$archive" ]]; then
            curl --fail --location --retry 3 "https://codeload.github.com/ServeurpersoCom/$repo/tar.gz/$commit" -o "$archive.part"
            mv "$archive.part" "$archive"
        fi
        echo "$hash  $archive" | sha256sum -c - >&2
        local temp
        temp=$(mktemp -d "$cache/extract.XXXXXX")
        tar -xzf "$archive" --strip-components=1 -C "$temp"
        mv "$temp" "$cache/$name-$commit"
    fi
    echo "$cache/$name-$commit"
}
ace=$(source_tree ace acestep.cpp 973517be024ff8b6bbd50e0adc9e308ab2ed71b3 03be6fb9f19caa80a60df2113d275b0cea0fd197f3d2985a3f9cd8d515213613)
ggml=$(source_tree ggml ggml ef4555b7aede4467a5de803b103615e0a5f30dd8 5e9c6bc3f06804d437d1ff4cbc5070593de3f3e0a25bd9dd34029e28e94a4c6d)
ndk=${RICO_NDK:-$ANDROID_SDK_ROOT/ndk/28.2.13676358}
build="$cache/build-$abi"
bin="$ndk/toolchains/llvm/prebuilt/${RICO_NDK_HOST:-linux-x86_64}/bin"
case "$abi" in
    arm64-v8a) triple=aarch64-linux-android ;;
    x86_64) triple=x86_64-linux-android ;;
    *) echo "Unsupported ABI $abi" >&2; exit 1 ;;
esac
mkdir -p "$build"
guard="$build/rico-parent.o"
if [[ ! -f "$guard" || app/native/parent.c -nt "$guard" ]]; then
    "$bin/${triple}28-clang" -O2 -fPIE -c app/native/parent.c -o "$guard"
    # CMake cannot track an object supplied through linker flags.
    rm -f "$build/ace-synth"
fi
cmake -S "$ace" -B "$build" -DCMAKE_BUILD_TYPE=Release \
    -DCMAKE_TOOLCHAIN_FILE="$ndk/build/cmake/android.toolchain.cmake" \
    -DCMAKE_EXE_LINKER_FLAGS="$guard" -DANDROID_ABI="$abi" -DANDROID_PLATFORM=android-28 -DANDROID_STL=c++_static \
    -DGGML_SOURCE_DIR="$ggml" -DBUILD_SHARED_LIBS=OFF -DGGML_NATIVE=OFF \
    -DGGML_OPENMP=OFF -DGGML_LLAMAFILE=OFF -DGGML_CPU_KLEIDIAI=OFF \
    -DGGML_AVX=OFF -DGGML_AVX2=OFF -DGGML_FMA=OFF -DGGML_F16C=OFF
cmake --build "$build" --target ace-synth --parallel "${RICO_JOBS:-2}"
"$ndk/toolchains/llvm/prebuilt/${RICO_NDK_HOST:-linux-x86_64}/bin/llvm-strip" -o "$destination" "$build/ace-synth"
