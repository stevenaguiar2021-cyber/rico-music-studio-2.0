# Architecture and feasibility

## Samsung test matrix

The target tablet model, installed software and free storage are unknown. Samsung's Galaxy Tab S11 family provides a reference Android 16 configuration with MediaTek Dimensity 9400+ and 12–16 GB RAM. The published Tab A9+ configurations span 4–8 GB RAM, which is useful for planning a lower-memory studio test. Treat both as reference configurations and measure the exact tablet before enabling models. [Galaxy Tab S11 specifications](https://news.samsung.com/us/samsung-unveils-galaxy-tab-s11-series/) · [Galaxy Tab A9+ specifications](https://image-us.samsung.com/SamsungUS/samsungbusiness/pdf/spec-sheets/NCM449612_Tab_A9_B2B_Spec_Sheet_r2Lc.pdf#page=2)

## Native Android first

API 28 minimum, API 36 target. Java Android Views give the studio platform microphone permission, tablet resizing, TalkBack semantics and Android file pickers in a small APK. A Tone.js and wavesurfer.js WebView would provide a mature browser sequencer and waveform UI but would still require native document and microphone lifecycle integration. Tone.js owns its Web Audio graph, and wavesurfer.js documents full-file decode memory limits. Both keep value for a web application. The studio currently needs one owned graph and one editable source format.

Reuse Android AudioRecord for 48 kHz mono PCM capture, SoundPool for one-shot pad hits, MediaPlayer for transport, AtomicFile for private project commits, and the Storage Access Framework for WAV import/export. A native AAudio probe exercises short microphone and speaker streams. Oboe adds mature stream selection and device workarounds. Adopt it when a measured need warrants replacing the current platform I/O path, with an explicit streaming and scheduling test.

Reference APIs: [AudioRecord](https://developer.android.com/reference/android/media/AudioRecord), [SoundPool](https://developer.android.com/reference/android/media/SoundPool), [MediaPlayer](https://developer.android.com/reference/android/media/MediaPlayer), [AAudio](https://developer.android.com/ndk/guides/audio/aaudio/aaudio), [Storage Access Framework](https://developer.android.com/training/data-storage/shared/documents-files), [Android 16](https://developer.android.com/about/versions/16), [16 KB page sizes](https://developer.android.com/guide/practices/page-sizes).

## One project model

Each project has a UUID folder under app-private storage, one atomic versioned JSON document and immutable PCM WAV sources identified by generated UUIDs. Each clip references a source and a trim/effect recipe. The optional source reference and effect controls have backward-compatible defaults in version 1. Unknown versions fail open without rewriting the bytes. A split creates two ranges referencing the same source. Arrangement regions reference a clip with a bar offset, pan, level and mute. Shared clip edits affect all regions and pads referencing it. No stored names are used as filesystem paths.

A save writes the source before atomically publishing the new state. A process interruption between these writes can leave an unreferenced original. Undo/redo uses up to 32 serialized project snapshots for the active session; it preserves source files and does not survive an app restart. Uninstalling removes private projects. Named versions survive process restarts. Project ZIP backups capture current state and its referenced original audio. Restoration validates project structure, entry names, audio format and inflated sizes before publishing a new private project directory.

Current application limits are 32 clips, 12 arrangement regions, 8 bars, 60–180 BPM, 60 seconds per source, and 2 seconds per pad hit. WAV intake supports mono or stereo 16-bit PCM at 8–96 kHz and bounds RIFF size at 24 MB before allocation. Project input, audio processing and export use a background worker except short state commits. Only the selected source waveform is cached. The design target for internal working buffers during a maximum mix is below 100 MiB, excluding Android overhead. It still needs a measured device peak.

## Audio and controls

The sequencer supports up to eight patterns with per-bar assignment and per-hit velocity. Schema v1 projects migrate to one repeating pattern. Absolute frame positions are rounded independently from tempo at 48 kHz, keeping offline frame error within half a frame and avoiding accumulated rounding. Odd steps can be delayed by swing. Pad auditions use SoundPool independently of the rendered sequencer. Playback latency and hardware drift require measurements. There is no managed Java audio callback in the render path.

Original audio remains immutable. Trim, reverse, fades, linked speed/pitch, gain, warm low-pass blend, saturation, feedback echo and a stereo-linked compressor are rendered in memory. Echo uses a 180 ms circular buffer and 28% feedback. Compression uses a peak envelope, 8 ms attack and 90 ms release. Region mix resampling is linear. Final assembly scales the whole stereo mix to at most 29,000 PCM counts; it does not perform loudness targeting. Audio exports include 48 kHz stereo PCM WAV and FLAC through Android MediaCodec. The MIDI writer exports pattern events with tempo, swing and velocity. Share URIs are read-only and narrowly scoped to generated files.

## Upstream selection

| Candidate | Useful inherited behavior | Decision |
| --- | --- | --- |
| acestep.cpp | C++/GGML CPU/Vulkan engine, DiT-only and LLM paths, WAV output, Termux build script | The APK packages the pinned CPU engine as an extracted native executable. The app runs it in a separate process with optional verified GGUF files. |
| ACE-Step 1.5 | Reference weights, more complete task support, Python pipeline | Model and quality reference. Python/PyTorch runtime does not fit the tablet app. |
| HOT-Step-CPP | Desktop application using acestep.cpp and several other engines | Reference for workflows and local inference. Desktop host runtime is wider than current needs. |
| AceFlow / awesome-ace-step | ACE-Step web orchestration and ecosystem index | AceFlow uses Python and has no observed license metadata. The CC0 index helps discovery. |
| Oboe | Android low-latency audio, AAudio/OpenSL ES selection | Preferred candidate for a streaming engine after device measurements. |
| sfizz / FluidSynth | SFZ and SoundFont 2 instruments | Consider when instrument packs arrive. The specified sfizz repository is archived. FluidSynth requires LGPL distribution review and separate sample rights. |
| Tone.js / wavesurfer.js | Web Audio graph/scheduling and waveform regions | Evaluated as a WebView path. Keep native I/O and avoid a second audio graph. |
| FFmpeg / SoundTouch | Broader codecs and independent pitch/tempo | Revisit for verified formats and independent stretch. FFmpeg license varies with build flags; SoundTouch offers LGPL terms. |
| LMMS / Pedalboard | Mature desktop sequencing and reusable effects | Desktop C++/Qt or Python/JUCE integration and GPL terms are disproportionate to the current Android slice. |
| Basic Pitch / Demucs | TFLite/ONNX transcription assets; source separation | Consider Basic Pitch for Hum to Melody. Demucs reference repo is archived and its Python/PyTorch runtime needs a separate mobile feasibility effort. |

The APK bundles ACE-Step, ggml and the Sonic time/pitch processor. The three GGUF model files are optional separate imports. The starter kit uses 16 deterministic original synthesized one-shots. Sample licenses and model redistribution require separate intake if added. Runway remains outside the APK.

## Neural probe reproduction

Test with CMake 3.31.10, GCC 14 on the workstation, or NDK r28c on Android. Source and model revisions are in THIRD_PARTY_NOTICES. Download and inspect the two exact source trees separately. Keep models and build trees out of this repository.

```sh
cmake -S "$ACE_SOURCE" -B ace-host -DGGML_SOURCE_DIR="$GGML_SOURCE" \
  -DCMAKE_BUILD_TYPE=Release -DBUILD_SHARED_LIBS=OFF -DGGML_OPENMP=OFF \
  -DGGML_CPU_KLEIDIAI=OFF -DGGML_BUILD_TESTS=OFF -DGGML_BUILD_EXAMPLES=OFF
cmake --build ace-host --target ace-synth -j 2
python3 scripts/neural-probe.py ace-host/ace-synth "$MODELS" ace-results

cmake -S "$ACE_SOURCE" -B ace-android -DGGML_SOURCE_DIR="$GGML_SOURCE" \
  -DCMAKE_TOOLCHAIN_FILE="$ANDROID_NDK_ROOT/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-28 -DGGML_NATIVE=OFF \
  -DCMAKE_BUILD_TYPE=Release -DBUILD_SHARED_LIBS=OFF -DGGML_OPENMP=OFF \
  -DGGML_CPU_KLEIDIAI=OFF -DGGML_BUILD_TESTS=OFF -DGGML_BUILD_EXAMPLES=OFF
cmake --build ace-android --target ace-synth -j 2
```

The workstation fixture runs the diffusion model (DiT) with its embedding and VAE, omitting the optional language-model stage. The model directory should contain only the three named, checksum-verified assets in the probe script. Linux peak RSS is a process measurement. It does not include ordinary filesystem page cache and cannot predict Android residency, throttling, or operator quality.
