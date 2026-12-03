# Engineering checkpoint

- Current release: GPT Music Studio v0.2.1, source `b3ec992`, published APK in downloads commit `dfb199f`. The Android package is `studio.gpt.music` and the export provider is `studio.gpt.music.exports`. Previous GPT-built RICO 0.2.0 project archives can be restored in the renamed app.

- Public repository [rico-music-studio-2.0](https://github.com/stevenaguiar2021-cyber/rico-music-studio-2.0), branch `main`. The original README commit is preserved in history. The current checkpoint is available with `git rev-parse HEAD`.
- API 36 Android app and ARM64 native diagnostic build locally. Version 0.1.1 adds PCM extensible WAV import and keeps healthy projects accessible when a separate project file cannot be read.
- Offline workflow implemented for a 16-pad procedural groove, microphone/WAV intake, editing, per-project library, arrangement, autosave and WAV export. Details and test coverage are in README.md and VERIFICATION.md.
- ACE-Step/Oboe source choices and exact inspected revisions are in ARCHITECTURE.md and THIRD_PARTY_NOTICES.
- Source `8f8d691` on main, tagged v0.2.0, packages ACE-Step CPU, Sound Lab independent pitch/speed, Smart Chop, versioned multi-pattern arrangement, live pad capture, personal sounds, project backup/restore, and WAV, MIDI and FLAC export in one app. Three separate optional GGUF imports total 2,567,276,160 bytes. Short drafts use six seconds. Longer takes require a successful draft and additional free memory.
- The public ARM64 APK is in downloads commit `b00dfba`. The downloaded copy matches the local APK byte-for-byte and has the same signing certificate as v0.1.1. Previous versions and original source history remain available.
- Local JDK 21 host tests passed 146 audio assertions, MIDI timing/velocity and model import/replacement/cancellation checks. Both the signature verifier and 16 KiB alignment verifier passed. CI traces and hardware limits are in VERIFICATION.md.
- Android 16 emulator acceptance passed, including offline neural generation, cancellation, model import and WAV/FLAC export. See VERIFICATION.md for audio fixtures and benchmarks.
- Physical Samsung verification is open. Next device checks are microphone-to-pad latency, underruns, sustained thermal behavior, and listening comparisons for generated clips and vocals. Full-song neural generation, stem separation and Runway integration are open.
