#!/usr/bin/env python3
"""Install a debuggable RICO APK on a disposable Android emulator and check its UI."""
import argparse
import io
import json
import os
from pathlib import Path
import re
import subprocess
import time
import wave
import xml.etree.ElementTree as ET

PACKAGE = "studio.rico.music"
ACTIVITY = PACKAGE + "/studio.rico.MainActivity"
DUMP = "/sdcard/rico-test-window.xml"
ADB = Path(os.environ.get("ANDROID_SDK_ROOT", ".")) / "platform-tools" / "adb"


def adb(*args, timeout=25):
    return subprocess.check_output([str(ADB), *args], timeout=timeout)


def shell(*args):
    return adb("shell", *args).decode().strip()


def launch():
    result = shell("am", "start", "-W", "-n", ACTIVITY)
    if "Status: ok" not in result:
        raise AssertionError(result)
    print(result, flush=True)


def screen():
    shell("uiautomator", "dump", DUMP)
    return list(ET.fromstring(adb("exec-out", "cat", DUMP)).iter("node"))


def wait_for(label, enabled=False):
    deadline = time.monotonic() + 45
    while time.monotonic() < deadline:
        try:
            nodes = screen()
        except (ET.ParseError, subprocess.CalledProcessError, subprocess.TimeoutExpired):
            continue
        for node in nodes:
            if label in (node.get("text"), node.get("content-desc")):
                if not enabled or node.get("enabled") == "true":
                    bounds = tuple(map(int, re.findall(r"\d+", node.get("bounds", ""))))
                    if len(bounds) == 4 and bounds[2] > bounds[0] and bounds[3] > bounds[1]:
                        return bounds
        time.sleep(.25)
    raise AssertionError(f"Missing visible Android control: {label}")


def tap(label):
    left, top, right, bottom = wait_for(label, enabled=True)
    shell("input", "tap", str((left + right) // 2), str((top + bottom) // 2))
    print(f"Tapped {label}", flush=True)


def app_file(path):
    return adb("exec-out", "run-as", PACKAGE, "cat", path)


def project_state():
    directories = shell("run-as", PACKAGE, "ls", "files/projects").splitlines()
    if len(directories) != 1 or not re.fullmatch("[0-9a-f-]{36}", directories[0]):
        raise AssertionError("Expected one project in the fresh app")
    return json.loads(app_file(f"files/projects/{directories[0]}/project.json"))


def check_wav(data):
    with wave.open(io.BytesIO(data), "rb") as audio:
        if (audio.getframerate(), audio.getnchannels(), audio.getsampwidth()) != (48000, 2, 2):
            raise AssertionError("Expected stereo 48 kHz PCM16")
        pcm = audio.readframes(audio.getnframes())
        if audio.getnframes() < 48000 or not any(pcm):
            raise AssertionError("Expected a non-silent mix longer than one second")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    args = parser.parse_args()
    if shell("getprop", "ro.kernel.qemu") != "1" and shell("getprop", "ro.boot.qemu") != "1":
        raise SystemExit("This test requires a disposable Android emulator.")
    if "package:" + PACKAGE in shell("pm", "list", "packages", "--user", "0", PACKAGE).splitlines():
        raise SystemExit("Use a fresh emulator without an existing RICO install.")
    if shell("getprop", "ro.build.version.sdk") != "36":
        raise SystemExit("This smoke test requires Android 16.")
    print(adb("install", str(args.apk), timeout=60).decode(), flush=True)
    launch()
    wait_for("First Session")
    tap("Create Music")
    tap("Pocket groove")
    wait_for("Beat Machine")
    tap("Stop")
    before = project_state()
    if not any(before["steps"]):
        raise AssertionError("Groove did not persist a pattern")
    preview = app_file("cache/preview.wav")
    check_wav(preview)
    Path("build/android-app-preview.wav").write_bytes(preview)
    shell("am", "force-stop", PACKAGE)
    launch()
    wait_for("First Session")
    if project_state() != before:
        raise AssertionError("Project changed across a process restart")

    tap("Arrange")
    wait_for("Arrangement")
    tap("Save WAV")
    tap("Save")
    wait_for("WAV saved.")
    exports = shell("find", "/storage/emulated/0", "-type", "f", "-name", "'First Session.wav'").splitlines()
    if len(exports) != 1:
        raise AssertionError("Expected exactly one First Session.wav in Android shared storage")
    local_export = Path("build/android-app-export.wav")
    adb("pull", exports[0], str(local_export))
    exported = local_export.read_bytes()
    check_wav(exported)
    if exported != preview:
        raise AssertionError("The document-picker export differs from the reopened project's preview")
    print("Android 16 launch, groove preview, cold reopen, and document export passed.", flush=True)


if __name__ == "__main__":
    main()
