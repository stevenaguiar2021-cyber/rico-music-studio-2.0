# Engineering checkpoint

- Repository `rico-music-studio`, branch `main`. The current exact checkpoint is available with `git rev-parse HEAD`. Studio implementation commit `41242c3`.
- API 36 Android app and ARM64 native diagnostic build locally. GitHub private repository creation was rejected through GraphQL and REST (`HTTP 403: Resource not accessible by integration`).
- Offline workflow implemented for a 16-pad procedural groove, microphone/WAV intake, editing, per-project library, arrangement, autosave and WAV export. Details and test coverage are in README.md and VERIFICATION.md.
- ACE-Step/Oboe source choices and exact inspected revisions are in ARCHITECTURE.md and THIRD_PARTY_NOTICES.
- CPU-only ACE-Step produced a valid six-second neural WAV on Linux, outside the app. The Android ARM64 CLI compiled. See VERIFICATION.md for measured runtime, peak RSS and output peaks.
- Eight Android ART persistence/render assertions passed with a verified 9.6-second WAV. The Android 16 software emulator reached ART and recovered from a framework startup watchdog. Its package installation timed out after that recovery. No Samsung hardware is connected.
- Next gate: run the shipped APK on the intended Samsung model with a real recording, sampled pad hit, cold reopen and on-device export. Collect the device audio report and record tap-to-sound latency, memory, interruptions, thermals and 16 KB page compatibility where applicable.
- Keep device inference experimental until the pinned C++ CLI demonstrates a valid short Android result with enough memory and time headroom. Integrate model management, scheduler and cancellation only after that gate. The optional cloud/video work comes after reliable audio export.
