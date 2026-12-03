#!/usr/bin/env python3
"""Manually dispatched, real-weight inference test in the installed offline Android app."""
import argparse
import array
import hashlib
import importlib.util
import io
import json
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import time
import wave

ROOT = Path(__file__).resolve().parent
REVISION = "666ac70204440867d8c01ba4b119cc79c95b370a"
MODEL_BASE = f"https://huggingface.co/Serveurperso/ACE-Step-1.5-GGUF/resolve/{REVISION}/"


def load_script(stem):
    spec = importlib.util.spec_from_file_location(stem, ROOT / (stem + ".py"))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


ui = load_script("test-android-app")
models = load_script("neural-probe").MODELS


def verify_model(path, size, checksum):
    if path.stat().st_size != size:
        raise AssertionError(f"Wrong length for {path.name}")
    with path.open("rb") as reader:
        if hashlib.file_digest(reader, "sha256").hexdigest() != checksum:
            raise AssertionError(f"Wrong SHA-256 for {path.name}")


def stage_models(model_dir):
    # Seed the two largest weights in the same private directory as the importer
    # to conserve guest disk. Exercise the actual Android picker for the decoder.
    ui.shell("run-as", ui.PACKAGE, "mkdir", "-p", "files/models")
    with tempfile.TemporaryDirectory() as temp:
        for name, (size, checksum) in models.items():
            path = (model_dir or Path(temp)) / name
            if model_dir is None:
                subprocess.run(["curl", "--fail", "--silent", "--show-error", "--location",
                                "--retry", "3", "--max-time", "420", MODEL_BASE + name,
                                "--output", str(path)], check=True)
            verify_model(path, size, checksum)
            if name == "vae-BF16.gguf":
                ui.adb("push", str(path), "/sdcard/Download/decoder.gguf", timeout=180)
            else:
                with path.open("rb") as stream:
                    # exec-in preserves arbitrary binary input, and run-as writes as the app UID.
                    subprocess.run([str(ui.ADB), "exec-in", "run-as", ui.PACKAGE,
                                    "sh", "-c", f"'cat > files/models/{name}'"],
                                   stdin=stream, check=True, timeout=240)
                stored = ui.shell("run-as", ui.PACKAGE, "stat", "-c", "%s", "files/models/" + name)
                if int(stored) != size:
                    raise AssertionError(f"Incomplete Android write for {name}")
            if model_dir is None:
                path.unlink()


def select_decoder(filename):
    ui.tap("Manage models")
    ui.tap("Audio decoder")
    ui.tap("Import file")
    # DocumentsUI opens the last visited folder, or Recents on a fresh installation.
    labels = {node.get("text") for node in ui.screen().iter("node")}
    if filename not in labels:
        ui.tap("Show roots")
        ui.tap("Downloads")
    ui.tap(filename)


def child_rss_kib():
    app_pids = ui.shell("pidof", ui.PACKAGE).split()
    seen = 0
    for row in ui.shell("ps", "-A", "-o", "PID,PPID,NAME").splitlines()[1:]:
        parts = row.split()
        if len(parts) != 3 or parts[1] not in app_pids:
            continue
        try:
            status = ui.shell("run-as", ui.PACKAGE, "cat", f"/proc/{int(parts[0])}/status")
        except subprocess.CalledProcessError:
            continue  # The child may have completed while sampling.
        match = re.search(r"^VmHWM:\s+(\d+) kB", status, re.MULTILINE)
        if match:
            seen = max(seen, int(match.group(1)))
    return seen


def check_cancellation():
    initial = ui.project_state()
    ui.tap("Generate 6-second draft")
    ui.tap("Generate")
    ui.tap("Cancel")
    ui.wait_for("Canceled.")
    if ui.project_state() != initial:
        raise AssertionError("Canceling generation changed the saved project")
    print("Canceled generation with the project intact.", flush=True)


def verify_generation():
    before = ui.project_state()[1]
    before_ids = {clip["id"] for clip in before["clips"]}
    ui.tap("Generate 6-second draft")
    start = time.monotonic()
    ui.tap("Generate")
    peak_rss = 0
    while time.monotonic() - start < 900:
        child_rss = child_rss_kib()
        peak_rss = max(peak_rss, child_rss)
        project, state = ui.project_state()
        new_clips = [clip for clip in state["clips"] if clip["id"] not in before_ids]
        if new_clips:
            break
        if time.monotonic() - start > 15 and not child_rss:
            visible = [n.get("text") for n in ui.screen().iter("node")]
            if "Generate 6-second draft" in visible:
                raise AssertionError(f"Engine returned without a clip. Android window: {visible}")
        time.sleep(2)
    else:
        visible = [(n.get("text") or n.get("content-desc")) for n in ui.screen().iter("node")]
        raise AssertionError(f"Neural draft did not reach the project. Window: {list(filter(None, visible))}")
    elapsed = time.monotonic() - start
    if len(new_clips) != 1 or new_clips[0]["name"] != "Neural draft 2417":
        raise AssertionError(f"Unexpected generated clip: {new_clips}")
    source = f"files/projects/{project}/{new_clips[0]['source']}.wav"
    wav = ui.app_file(source)
    ui.check_wav(wav)
    with wave.open(io.BytesIO(wav), "rb") as reader:
        frames = reader.getnframes()
        if frames != 6 * 48000:
            raise AssertionError(f"Expected a six-second neural draft, got {frames} frames")
        pcm = array.array("h", reader.readframes(frames))
        if sys.byteorder != "little":
            pcm.byteswap()
    ui.shell("am", "force-stop", ui.PACKAGE)
    ui.launch()
    if ui.project_state() != (project, state) or ui.app_file(source) != wav:
        raise AssertionError("Generated project or source changed across cold restart")
    report = {
        "environment": "Android 16 KVM emulator", "abi": ui.shell("getprop", "ro.product.cpu.abi"),
        "android_fingerprint": ui.shell("getprop", "ro.build.fingerprint"),
        "seconds_tap_to_persist_poll": round(elapsed, 2),
        "engine_peak_rss_kib_observed": peak_rss or None,
        "model_bytes": sum(size for size, _ in models.values()),
        "seed": 2417, "channels": 2, "sample_rate_hz": 48000, "frames": frames,
        "full_scale_samples": sum(v in (-32768, 32767) for v in pcm),
        "sha256": hashlib.sha256(wav).hexdigest(),
    }
    Path("build/android-neural-draft.wav").write_bytes(wav)
    output = json.dumps(report, indent=2) + "\n"
    Path("build/android-neural-results.json").write_text(output)
    print(output, flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--models", type=Path, help="Use previously downloaded, hash-verified weights")
    args = parser.parse_args()
    if ui.shell("getprop", "ro.boot.qemu") != "1" and ui.shell("getprop", "ro.kernel.qemu") != "1":
        raise SystemExit("Use a disposable emulator with the debuggable app installed.")
    if ui.shell("settings", "get", "global", "airplane_mode_on") != "1":
        raise SystemExit("Enable airplane mode before the offline generation test.")
    if "package:" + ui.PACKAGE not in ui.shell("pm", "list", "packages", "--user", "0", ui.PACKAGE).splitlines():
        ui.adb("install", "build/rico-emulator.apk", timeout=60)
    stage_models(args.models)
    ui.shell("wm", "user-rotation", "lock", "0")
    ui.shell("am", "force-stop", ui.PACKAGE)
    ui.launch()
    ui.tap("Create Music")
    ui.tap("On-device neural music")
    ui.shell("touch", "/sdcard/Download/invalid.gguf")
    select_decoder("invalid.gguf")
    ui.wait_for("File verification failed. Select the downloaded vae-BF16.gguf.")
    if "vae-BF16.gguf" in ui.shell("run-as", ui.PACKAGE, "ls", "files/models").splitlines():
        raise AssertionError("The importer accepted a truncated weight")
    select_decoder("decoder.gguf")
    # Reopen the neural screen after the asynchronous model import has finished.
    decoder = "files/models/vae-BF16.gguf"
    deadline = time.monotonic() + 150
    while time.monotonic() < deadline:
        if ui.shell("run-as", ui.PACKAGE, "ls", "files/models").splitlines().count("vae-BF16.gguf"):
            break
        time.sleep(1)
    else:
        raise AssertionError(f"Model importer did not publish {decoder}")
    ui.shell("am", "force-stop", ui.PACKAGE)
    ui.launch()
    ui.tap("Create Music")
    ui.tap("On-device neural music")
    check_cancellation()
    verify_generation()


if __name__ == "__main__":
    main()
