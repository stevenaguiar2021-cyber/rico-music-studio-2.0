#!/usr/bin/env python3
"""Install a debuggable GPT Music Studio APK on a disposable Android emulator and check its UI."""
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

PACKAGE = "studio.gpt.music"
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
    return ET.fromstring(adb("exec-out", "cat", DUMP))


def wait_for(label, enabled=False, rotation=None):
    deadline = time.monotonic() + 45
    nodes = []
    while time.monotonic() < deadline:
        try:
            hierarchy = screen()
        except (ET.ParseError, subprocess.CalledProcessError, subprocess.TimeoutExpired):
            continue
        nodes = list(hierarchy.iter("node"))
        if rotation is not None and hierarchy.get("rotation") != str(rotation):
            continue
        for node in nodes:
            labels = (node.get("text", "").casefold(), node.get("content-desc", "").casefold())
            if label.casefold() in labels:
                if not enabled or node.get("enabled") == "true":
                    bounds = tuple(map(int, re.findall(r"\d+", node.get("bounds", ""))))
                    if len(bounds) == 4 and bounds[2] > bounds[0] and bounds[3] > bounds[1]:
                        return bounds
        time.sleep(.25)
    visible = [n.get("text") or n.get("content-desc") for n in nodes]
    raise AssertionError(f"Missing visible Android control: {label}. Window labels: {[v for v in visible if v]}")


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
    state = json.loads(app_file(f"files/projects/{directories[0]}/project.json"))
    return directories[0], state


def check_recording():
    tap("Home")
    tap("Record Anything")
    tap("While using the app")
    tap("Stop recording")
    wait_for("Sound saved to your project.")
    project_id, state = project_state()
    clips = state["clips"]
    if len(clips) != 1 or clips[0]["name"] != "Recording 1":
        raise AssertionError("Expected exactly one saved recording")
    clip = clips[0]
    original_path = f"files/projects/{project_id}/{clip['source']}.wav"
    original = app_file(original_path)
    with wave.open(io.BytesIO(original), "rb") as audio:
        if (audio.getframerate(), audio.getnchannels(), audio.getsampwidth()) != (48000, 1, 2):
            raise AssertionError("Expected a mono 48 kHz PCM16 recording")
        if audio.getnframes() == 0:
            raise AssertionError("Microphone capture did not write samples")
    tap("Reverse")
    _, state = project_state()
    if not state["clips"][0]["reverse"] or app_file(original_path) != original:
        raise AssertionError("The edit must persist while keeping original recording bytes")
    tap("Assign to pad")
    tap("1. Kick")
    wait_for("Pad 1, Recording 1")
    _, state = project_state()
    if state["pads"][0] != clip["id"]:
        raise AssertionError("The saved recording was not assigned to pad 1")
    tap("Sound Lab")
    tap("Add to arrangement")
    wait_for("Arrangement")
    _, state = project_state()
    if not any(region["clip"] == clip["id"] for region in state["regions"]):
        raise AssertionError("The recording did not reach the arrangement")
    print("Android permission, recording, non-destructive edit, pad assignment, and arrangement passed.", flush=True)


def check_landscape():
    before = project_state()
    tap("Easy mode")
    wait_for("Producer mode")
    shell("wm", "user-rotation", "lock", "1")
    wait_for("Arrangement", rotation=1)
    wait_for("Pan", rotation=1)
    tap("Beats")
    wait_for("Pad 1, Recording 1", rotation=1)
    if project_state() != before:
        raise AssertionError("Switching to Producer mode in landscape changed the project")
    print("Android landscape and Producer controls retained the same project.", flush=True)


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
        raise SystemExit("Use a fresh emulator without an existing GPT Music Studio install.")
    if shell("getprop", "ro.build.version.sdk") != "36":
        raise SystemExit("This smoke test requires Android 16.")
    print(adb("install", str(args.apk), timeout=60).decode(), flush=True)
    launch()
    wait_for("First Session")
    tap("Create Music")
    tap("Pocket groove")
    wait_for("Beat Machine")
    wait_for("Playback finished.")
    tap("Stop")
    project_id, before = project_state()
    if not any(before["steps"]):
        raise AssertionError("Groove did not persist a pattern")
    preview = app_file("cache/preview.wav")
    check_wav(preview)
    Path("build/android-app-preview.wav").write_bytes(preview)
    shell("am", "force-stop", PACKAGE)
    launch()
    wait_for("First Session")
    if project_state() != (project_id, before):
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
    tap("Save FLAC")
    tap("Save")
    wait_for("FLAC saved.")
    files = shell("find", "/storage/emulated/0", "-type", "f", "-name", "'First Session.flac'").splitlines()
    if len(files) != 1:
        raise AssertionError("Expected one exported FLAC document")
    destination = Path("build/android-app-export.flac")
    adb("pull", files[0], str(destination))
    decoded = subprocess.check_output(["flac", "--silent", "--decode", "--force-raw-format",
                                       "--endian=little", "--sign=signed", "--stdout", str(destination)])
    with wave.open(io.BytesIO(exported), "rb") as wav:
        if decoded != wav.readframes(wav.getnframes()):
            raise AssertionError("The installed app's FLAC differs from its PCM mix")
    print("Installed app FLAC export independently decoded bit-for-bit.", flush=True)
    check_recording()
    check_landscape()


if __name__ == "__main__":
    main()
