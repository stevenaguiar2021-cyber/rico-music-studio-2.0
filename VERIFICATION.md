# Verification

Tool check: Linux x86-64 Cloud workspace, Xeon Platinum 8573C, effective CPU quota of 2, 8 GiB cgroup memory ceiling, no /dev/kvm and no connected Samsung tablet. Build toolchain was Temurin 21.0.9+10, Android platform 36 r2, Build Tools 36.0.0, NDK 28.2.13676358, and CMake 3.31.10 for ACE-Step. Tool archives were checked against Android's repository metadata or the publisher's SHA-256.

## GPT Music Studio 0.2.1

`scripts/test-core.sh` passed 146 audio assertions, MIDI checks and model import tests. `scripts/build-apk.sh` produced a signed, 16 KiB-aligned ARM64 APK. Android Build Tools confirmed the launcher label “GPT Music Studio”, package `studio.gpt.music`, and provider `studio.gpt.music.exports`. The public download matched the local APK byte-for-byte and passed signature verification. SHA-256: `c1ed08494295b3fccb00baca8eeed9277436bbab0bdd6da7688eeb3ae2d199f2`. [Release](https://github.com/stevenaguiar2021-cyber/rico-music-studio-2.0/releases/tag/v0.2.1)

On an Android 16 x86-64 emulator, a separately signed legacy app with the original RICO package and provider was installed first. GPT Music Studio then installed, recorded, reopened a project and exported WAV and FLAC. Both package paths were present and the legacy app launched again with its project directory intact. [Side-by-side verification](https://github.com/stevenaguiar2021-cyber/rico-music-studio-2.0/actions/runs/47222379340)

## Version 0.2.0 integrated ARM64 preview

Local Linux x86-64, JDK 21, Android API 36, NDK r28c. `scripts/test-core.sh` passed 146 audio assertions, independently parsed MIDI timing, velocity and duration, and validated model import, invalid digests, interruption and cancellation. `scripts/build-apk.sh` completed v3 signing and 16 KiB alignment verification. The extracted ARM64 engine requests Android linker64 and has 16 KiB aligned LOAD segments.

The signed APK from the public downloads commit was compared with the local copy using `cmp` and `apksigner verify --print-certs`. SHA-256 is `2830f6287c17d4df59edf65c9df81df6032cb0f22cb14a840b1462245e160a50`. The certificate matches v0.1.1. [Download and installation instructions](https://github.com/stevenaguiar2021-cyber/rico-music-studio-2.0/releases/tag/v0.2.0)

An isolated native ARM64 Linux runner executed the APK engine with Android API 28 Bionic and the pinned model bytes. The six-second fixture took 79.459 seconds and reached 1,870,304 KiB peak RSS. Independent ffprobe inspection confirmed stereo 48 kHz PCM16. Seven samples reached full scale. No physical tablet or listening assessment was used for this result. [CI run](https://github.com/stevenaguiar2021-cyber/rico-music-studio-2.0/actions/runs/47121001098) · [WAV](https://raw.githubusercontent.com/stevenaguiar2021-cyber/rico-music-studio-2.0/433829da34e9295a73f7d4bfbb1626d0288ecdc7/v0.2.0/arm64-neural-demo.wav)

The installed Android 16 x86-64 app generated a six-second stereo neural draft in airplane mode with Wi-Fi disabled. The test imported all three verified model files through the Android picker, rejected a bad file, canceled a job, generated a new clip and reopened the saved project. Tap to saved output took 168.9 seconds. The observed child peak RSS was 1,876,728 KiB, with zero full-scale samples in this fixture. The same run passed 30 project assertions, the recording-to-pad workflow and an independent bit-for-bit decode of the exported FLAC. The 12- and 24-second controls, full-song vocals, physical tablet timing and listening quality have separate acceptance gates. [Android verification](https://github.com/stevenaguiar2021-cyber/rico-music-studio-2.0/actions/runs/47122194428) · [Generated WAV](https://raw.githubusercontent.com/stevenaguiar2021-cyber/rico-music-studio-2.0/8d54c603e9a5c7c1904613f9e5579a699c277177/v0.2.0/android-neural-draft.wav)

## Version 0.1.1 on GitHub

The free Ubuntu runner booted an accelerated Android 16 x86-64 emulator. [Verification run](https://github.com/stevenaguiar2021-cyber/rico-music-studio-2.0/actions/runs/46793576916)

- `scripts/test-core.sh` passed 134 audio assertions. A valid 16-bit extensible WAV failed before the parser fix. Post-fix tests verify mono and stereo input, bounds on extension size and valid bits, and rejection of a float subtype.
- `scripts/test-android-project.sh` passed 12 assertions. The added cases verify bounded project-state reads and healthy project discovery with a second unreadable project present. The damaged file remained byte-identical.
- `scripts/test-android-app.py` installed and opened the x86-64 development test APK with airplane mode on and Wi-Fi disabled. It generated and completed playback of a groove, force-stopped and reopened the app, and saved through the Android document picker. The saved WAV matched the rendered preview byte for byte.
- The same UI run granted microphone permission, captured mono 48 kHz PCM16 frames, reversed the clip while preserving the original recording bytes, assigned it to a drum pad, and added it to the arrangement.
- FFprobe measured the document export at 9.600 seconds, stereo 48 kHz PCM16. FFmpeg measured −19.2 LUFS integrated and −1.1 dBTP. SHA-256: `55f6074bfe30243e9e8455eb5707b746286a399f932ad43916de6b5ac3a343d3`.
- The same emulator flow also passed with an isolated PulseAudio virtual playback and capture backend. [Virtual audio run](https://github.com/stevenaguiar2021-cyber/rico-music-studio-2.0/actions/runs/46793882736)
- The ARM64 development download built locally, passed signature and 16 KiB alignment checks, and matched the initial Cloud APK signing certificate. SHA-256: `29a1a6b8617efb2e44613844057cb8fc7985785eed22c1d9960c3d8a46fc9436`.

Earlier GitHub failures came from the runner's missing `sdkmanager`, the test treating an absent package as an error, and case-sensitive matching of the Android document picker's Save control. The workflow provisions checksum-pinned packages directly. These results cover emulator behavior. Physical tablet playback latency, microphone quality, usability, and on-device neural inference remain open.

The latest run repeated the workflow and rotated the emulator into landscape Producer mode. The Pan control was accessible, the custom pad remained available, and the project state matched exactly after rotation. [Landscape and Producer verification](https://github.com/stevenaguiar2021-cyber/rico-music-studio-2.0/actions/runs/46794491343)

## Initial Cloud evidence

| Check | Environment and result |
| --- | --- |
| Portable tests | `JAVA_HOME=… scripts/test-core.sh` passed 129 assertions. Checks PCM round-trip, truncated and malformed WAV intake, immutable source data, edits, compressor and echo behavior, swing/frame math, headroom and deterministic starter sounds. |
| Export fixture | `ffprobe` identified stereo 48 kHz PCM16, duration 8.000 seconds. FFmpeg EBU R128 reported −16.3 LUFS integrated, −3.6 dBTP true peak. This source-code fixture uses the app's renderer primitives. |
| API and ABI | `aapt2 dump badging` reported API 36 target, API 28 minimum, ARM64 and microphone permission. `apksigner verify` passed. `zipalign -c -P 16 4` passed, and native AAudio diagnostic ELF load segments have 0x4000 alignment. |
| Rebuild repeatability | Two consecutive ARM64 builds with identical inputs and the same locally generated signing key were byte-identical. SHA-256: `a5ff5a59e470c1bb36fb8b7de52d868682c9dec4aa6d4ca6ca7732f7b2ce5836`. |
| Neural ARM64 cross-compile | Pinned upstream `ace-synth` built with the NDK r28c Android toolchain. `file` identified an Android aarch64 ELF with `/system/bin/linker64` and compatibility starting API 28. Native runtime inference is a separate gate. |

## Android 16 runtime and emulator limit

`ANDROID_SERIAL=emulator-5554 scripts/test-android-project.sh` passed eight assertions on the Android 16 x86-64 emulator using its ART, JSONObject and AtomicFile implementations. It created and reopened a project, verified that an edited clip references unchanged source audio, restored the sample pad and arrangement, rendered the mix and decoded the WAV back to identical PCM. FFprobe verified a 9.600-second, stereo 48 kHz PCM16 file. FFmpeg measured −19.1 LUFS integrated and −1.0 dBTP. SHA-256: `678b034aeaa503b52da1661d44e62a9e12f82680d9818af983d627925f2f03f4`.

The APK UI test was blocked during emulator startup. `adb install -r build/rico-emulator.apk` returned `Error: device is still booting.` Android's watchdog then killed `system_server` after a 64-second block in `LockSettingsService.onUserStarting`. The emulator eventually reported boot complete after restarting the framework. A nonstreaming install copied the test APK to the guest but timed out in PackageManager after 70 seconds. A final streamed retry also timed out. This Cloud host has no KVM and the emulator used software CPU emulation. The ART test ran separately from app installation. The permission dialog, microphone I/O, speaker output, UI orientation and Android document picker remain open verification items.

## Neural workstation run

The pinned, local `ace-synth` CPU process generated 6.000 seconds of stereo 48 kHz PCM16 with no LLM stage. Seed 2417, eight DiT steps, one engine-reported CPU thread, synthetic neo-soul text prompt, three validated GGUF assets. The emulated Android system was booting during this run, so the elapsed time includes concurrent Cloud load.

- 70.094 seconds wall time, 1,888,380 KiB peak process RSS (1.80 GiB), 2,567,276,160 bytes of weights (2.57 GB). Runtime memory and asset size are separate measurements.
- DiT generation 16.787 seconds, VAE decode 45.118 seconds. The VAE decode was the largest timed stage.
- FFmpeg confirmed a readable non-silent six-second output. It measured −18.8 LUFS and 0.0 dBTP. Seven samples were at PCM full scale. Musical quality and lyric accuracy were not evaluated.
- SHA-256 of the demo WAV: `9872f2f47a026270e32581dae4b3ed21377f9c4d160e9f0411e03b374af1ee5a`.
- Source archive SHA-256: `03be6fb9f19caa80a60df2113d275b0cea0fd197f3d2985a3f9cd8d515213613` for acestep.cpp and `5e9c6bc3f06804d437d1ff4cbc5070593de3f3e0a25bd9dd34029e28e94a4c6d` for GGML. Reproduce using the commands in ARCHITECTURE.md and asset hashes in scripts/neural-probe.py.

## Samsung acceptance workflow

1. Install the provided APK, enable airplane mode, open it and create a Pocket groove. Start and stop transport.
2. In Sound Lab, decline the microphone request once and exercise WAV import. Then grant microphone access, record a short clap and stop. Verify there is a waveform and that Original audibly plays the recorded source.
3. Trim and reverse the clap, audition it, undo it, redo it and assign it to a pad. Tap the pad live, toggle a step and play the beat. Place the edit in the arrangement and play the mix.
4. Force stop the app in Android Settings. Reopen and verify the recording, pad and track placement persisted. Export a WAV using the local Downloads folder and open it from My Files. Check codec, duration, peak and loudness on a trusted decoder if available.
5. On Home switch to Producer mode and run the device audio check. Copy the device model, Android version and both AAudio stream reports. Repeat with the internal speakers and the output device normally used for production. Burst and buffer length approximate buffering only. Measure end-to-end audio latency with a loopback setup before making latency claims.
6. Repeat in landscape, with TalkBack and with larger text. Measure completion time and actions for record, assignment, effect audition, undo and export. Test interruptions such as a call or permission revocation. Record any dropped streams, UI stalls, audio glitches, clipping, crashes or data loss.

No physical microphone, musical listening evaluation, tablet timing, power, memory or thermals are certified here.
