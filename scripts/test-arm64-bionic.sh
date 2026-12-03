#!/usr/bin/env bash
# Execute the exact APK engine on a native ARM64 Linux runner with Android API 28 Bionic.
# This checks the ARM binary's audio output. Android framework and tablet tests run separately.
set -euo pipefail
[[ $(uname -m) == aarch64 ]] || { echo 'Requires native Linux aarch64' >&2; exit 2; }
apk=$(realpath "${1:?APK path}")
models=$(realpath "${2:?Verified model directory}")
mkdir -p "${3:?Report directory}"
output=$(realpath "$3")
repo=$(cd "$(dirname "$0")/.." && pwd)
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
root="$work/root"
mkdir -p "$root/system"/{bin,lib64,etc} "$root"/{models,work,proc,sys,dev}
unzip -p "$apk" lib/arm64-v8a/librico_synth.so > "$root/engine"
chmod 755 "$root/engine"
readelf -hW "$root/engine" | grep -E 'Machine:.*AArch64'
readelf -lW "$root/engine" | grep -F 'Requesting program interpreter: /system/bin/linker64'
sha256sum "$root/engine" "$apk" > "$output/binary-sha256.txt"

# Official Google system image, identified by sys-img/android/sys-img2-3.xml
# (SHA-1 e209114dd0dfc2f4e0d328f5fd7367fec39ee1bd). No Android SDK libraries
# are redistributed. Only the test root uses the unmodified Bionic files.
curl --fail --silent --show-error --location --retry 2 --max-time 300 \
    https://dl.google.com/android/repository/sys-img/android/arm64-v8a-28_r02.zip \
    -o "$work/system.zip"
echo "86844d2edf6ba7c7f11261f6be3fb37788c985cfcf3b8924cfe9f57a1ccbc0a9  $work/system.zip" | sha256sum -c -
unzip -p "$work/system.zip" arm64-v8a/system.img | dd of="$work/system.img" bs=1M iflag=fullblock conv=sparse status=none
# The emulator image contains ext4. Handle both system-as-root and /system mount layouts.
prefix=/system
if ! debugfs -R 'stat /system/bin/linker64' "$work/system.img" 2>/dev/null | grep 'Inode:' >/dev/null; then
    prefix=
fi
for path in bin/linker64 lib64/libc.so lib64/libm.so lib64/libdl.so; do
    debugfs -R "dump $prefix/$path $root/system/$path" "$work/system.img"
    [[ -s "$root/system/$path" ]] || { echo "Missing Bionic $path" >&2; exit 1; }
done
chmod 755 "$root/system/bin/linker64"
# Run in a private mount and network namespace. Model bytes stay read-only.
# The process gets no capabilities after chroot drops to the invoking unprivileged UID.
cat > "$work/run-engine" <<'WRAPPER'
#!/usr/bin/env bash
set -euo pipefail
[[ $# == 6 && $1 == --models && $3 == --request && $5 == --device && $6 == CPU ]]
exec chroot --userspec="$RICO_TEST_USER" --groups="$RICO_TEST_GROUP" "$RICO_TEST_ROOT" /engine \
    --models /models --request "/work/${4##*/}" --device CPU
WRAPPER
chmod 755 "$work/run-engine"
sudo unshare --mount --net --propagation private bash -eu -o pipefail -s -- \
    "$root" "$models" "$output" "$(id -u):$(id -g)" "$(id -g)" "$repo" "$work/run-engine" <<'ISOLATED'
root=$1 models=$2 output=$3 identity=$4 group=$5 repo=$6 launcher=$7
mount --bind "$models" "$root/models"
mount -o remount,bind,ro "$root/models"
mount --bind "$output" "$root/work"
for name in proc sys; do
    mount --bind "/$name" "$root/$name"
    mount -o remount,bind,ro "$root/$name"
done
for name in null zero random urandom; do
    touch "$root/dev/$name"
    mount --bind "/dev/$name" "$root/dev/$name"
done
export RICO_TEST_USER="$identity" RICO_TEST_GROUP="$group" RICO_TEST_ROOT="$root"
python3 "$repo/scripts/neural-probe.py" "$launcher" "$models" "$output" --timeout 900
ISOLATED
python3 - "$output" <<'PY'
import hashlib
import json
import platform
import sys
import wave
from pathlib import Path

directory = Path(sys.argv[1])
wav = directory / 'neural-fixture0.wav'
with wave.open(str(wav), 'rb') as audio:
    assert audio.getnframes() == 288000 and audio.getframerate() == 48000
data = json.loads((directory / 'results.json').read_text())
data.update(environment='Linux ARM64 with Android API 28 Bionic in an offline chroot',
            kernel=platform.release(), waveform_sha256=hashlib.sha256(wav.read_bytes()).hexdigest())
(directory / 'arm64-results.json').write_text(json.dumps(data, indent=2) + '\n')
print(json.dumps(data, indent=2))
PY
