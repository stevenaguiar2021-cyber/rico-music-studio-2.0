# Engineering checkpoint

- Public repository [rico-music-studio-2.0](https://github.com/stevenaguiar2021-cyber/rico-music-studio-2.0), branch `main`. The original README commit is preserved in history. The current checkpoint is available with `git rev-parse HEAD`.
- API 36 Android app and ARM64 native diagnostic build locally. Version 0.1.1 adds PCM extensible WAV import and keeps healthy projects accessible when a separate project file cannot be read.
- Offline workflow implemented for a 16-pad procedural groove, microphone/WAV intake, editing, per-project library, arrangement, autosave and WAV export. Details and test coverage are in README.md and VERIFICATION.md.
- ACE-Step/Oboe source choices and exact inspected revisions are in ARCHITECTURE.md and THIRD_PARTY_NOTICES.
- CPU-only ACE-Step produced a valid six-second neural WAV on Linux, outside the app. The Android ARM64 CLI compiled. See VERIFICATION.md for measured runtime, peak RSS and output peaks.
- Eight Android ART persistence/render assertions passed with a verified 9.6-second WAV in the previous Cloud run. The Android 16 software emulator recovered from a framework startup watchdog, then timed out in package installation. The CI workflow now provisions pinned tools for a separate accelerated runtime check. No Samsung hardware is connected.
- Next gate: run the shipped APK on the intended Samsung model with a real recording, sampled pad hit, cold reopen and on-device export. Collect the device audio report and record tap-to-sound latency, memory, interruptions, thermals and 16 KB page compatibility where applicable.
- Keep device inference experimental until the pinned C++ CLI demonstrates a valid short Android result with enough memory and time headroom. Integrate model management, scheduler and cancellation only after that gate. The optional cloud/video work comes after reliable audio export.
