#!/usr/bin/env python3
"""Run a pinned acestep.cpp CPU feasibility fixture on a Linux workstation."""
import argparse
import array
import hashlib
import json
from pathlib import Path
import resource
import subprocess
import sys
import time
import wave

MODELS = {
    "acestep-v15-turbo-Q4_K_M.gguf": (
        1445710272, "55b4d8514850f3d0f82536f37e99673aaf48df802b5ae5b153eea32a2e2daa5e"),
    "Qwen3-Embedding-0.6B-Q8_0.gguf": (
        784144960, "972f23255e46adfe744a0eb9a0039f3c63988f65753b0968d776e8b27168c321"),
    "vae-BF16.gguf": (
        337420928, "0599862ac5d15cd308e1d2e368373aea6c02e25ebd1737ad4a4562a0901b0ef8"),
}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("binary", type=Path)
    parser.add_argument("models", type=Path)
    parser.add_argument("output", type=Path, help="Directory for the fixture, results and engine log")
    parser.add_argument("--timeout", type=int, default=240, help="Generation time limit in seconds")
    args = parser.parse_args()
    binary, models, output = (arg.resolve() for arg in (args.binary, args.models, args.output))
    output.mkdir(parents=True, exist_ok=True)
    for name, (size, checksum) in MODELS.items():
        path = models / name
        if path.stat().st_size != size:
            raise SystemExit(f"Wrong size for {name}")
        with path.open("rb") as model:
            if hashlib.file_digest(model, "sha256").hexdigest() != checksum:
                raise SystemExit(f"Wrong SHA-256 for {name}")

    request = output / "neural-fixture.json"
    request.write_text(json.dumps({
        "caption": "Instrumental neo-soul groove with warm electric piano and soft drums",
        "lyrics": "[Instrumental]",
        "bpm": 95,
        "duration": 6,
        "keyscale": "C minor",
        "timesignature": "4",
        "seed": 2417,
        "synth_model": "acestep-v15-turbo-Q4_K_M.gguf",
        "inference_steps": 8,
        "output_format": "wav16",
    }, indent=2) + "\n")
    generated = output / "neural-fixture0.wav"
    generated.unlink(missing_ok=True)
    start = time.monotonic()
    with (output / "engine.log").open("w") as log:
        try:
            code = subprocess.run(
                [str(binary), "--models", str(models), "--request", str(request), "--device", "CPU"],
                stdout=log, stderr=subprocess.STDOUT, timeout=args.timeout, check=False,
            ).returncode
        except subprocess.TimeoutExpired:
            code = 124
    elapsed = time.monotonic() - start
    report = {
        "exit_code": code,
        "wall_seconds": round(elapsed, 3),
        "max_rss_kib_linux": resource.getrusage(resource.RUSAGE_CHILDREN).ru_maxrss,
        "model_bytes": sum(size for size, _ in MODELS.values()),
    }
    if code == 0:
        try:
            with wave.open(str(generated), "rb") as audio:
                data = array.array("h")
                data.frombytes(audio.readframes(audio.getnframes()))
                if sys.byteorder != "little":
                    data.byteswap()
                report.update({
                    "rate": audio.getframerate(), "channels": audio.getnchannels(),
                    "duration_seconds": audio.getnframes() / audio.getframerate(),
                    "peak_pcm16": max(map(abs, data), default=0),
                    "at_full_scale": sum(x in (-32768, 32767) for x in data),
                })
                if (audio.getsampwidth() != 2 or audio.getnchannels() != 2 or
                        audio.getframerate() != 48000 or audio.getnframes() < 48000 or
                        len(data) != audio.getnframes() * 2 or report["peak_pcm16"] == 0):
                    report["validation_error"] = "Expected non-silent stereo 48 kHz PCM16"
        except (OSError, EOFError, wave.Error, ValueError) as error:
            report["validation_error"] = str(error)
    body = json.dumps(report, indent=2) + "\n"
    (output / "results.json").write_text(body)
    print(body, end="")
    return code or int("validation_error" in report)


if __name__ == "__main__":
    raise SystemExit(main())
