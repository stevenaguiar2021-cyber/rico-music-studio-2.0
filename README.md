# GPT Music Studio

GPT Music Studio is one offline Android app for ARM64 tablets. Record a sound, shape it in Sound Lab, play it on pads, and arrange a track. The APK includes 16 original sounds and a CPU neural music engine. Recording, editing, beat making and export work immediately. Neural generation requires a one-time model setup. No account, subscription or API key is required.

## Install on a Samsung tablet

1. Download the ARM64 APK from the [GitHub releases page](https://github.com/stevenaguiar2021-cyber/rico-music-studio-2.0/releases), save it to Downloads and open it in **My Files**.
2. If Android asks, enable **Install unknown apps** temporarily for the app opening the APK, then tap **Install**.
3. Open **GPT Music Studio**. Allow microphone access when you record. WAV import and beat creation work independently of the microphone permission.

GPT Music Studio uses its own Android identity, `studio.gpt.music`. You can keep Claude's RICO Music Studio installed alongside it. To migrate from the earlier GPT-built RICO 0.2.0, use **My Projects → Back up current project** there, then **My Projects → Restore a project backup** in GPT Music Studio. Existing .rico.zip backups work. The two apps have separate private files and neural model storage.

Requires Android 9 or newer and a 64-bit ARM Android runtime. This is a development-signed build. An update must use the same package ID, signing key and an equal or higher version code. If the key changes, Android may require an uninstall, which deletes private projects. Before changing devices or uninstalling, use **My Projects → Back up current project**. The ZIP contains the current arrangement, its edit settings and referenced original recordings. Use **Restore a project backup** to open a separate editable copy. Personal library entries, named versions and neural model files stay on the original device.

## Make a track

- **Create Music** offers two procedural instrumental grooves and the on-device neural generator.
- **Record Anything** captures up to 60 seconds. You can also import a mono or stereo 16-bit PCM WAV up to 60 seconds at 8–96 kHz.
- In **Sound Lab**, trim or split a recording, reverse it, or use **Smart Chop** to cut at detected attacks. **Original** and **Preview edit** let you hear the difference. Producer mode adds independent timing and tuning, reverb, echo, saturation, dynamics and noise gating. **Save to personal library** makes an edited sound available across projects.
- In **Beats**, play the 16 pads or enter hits on the step grid. Set tempo and swing, adjust velocity and assign patterns to bars. Duplicate a pattern for a variation. Use **Assign to pad** in Sound Lab to play a recording.
- In **Arrange**, place clips by bar and balance each layer. Save or share a stereo WAV. Export options also include stereo FLAC and a Standard MIDI File of the sequenced drum hits. A MIDI file carries note events and tempo. To keep the exact sound of a custom kit, export audio.
- **My Projects → Project versions** saves named versions for later restoration. Undo and redo are available during the editing session.
- **Magic Edit** recognizes local commands such as “warm up my voice”, “reverse this clip” and “add echo”. Preview the proposed edit before applying it.

## Make a neural draft on the tablet

1. Open **Create Music → On-device neural music → Manage models**. For each of the three entries choose its browser download, wait for it to finish, then use **Import file** and choose that file from Downloads. The app checks the exact size and SHA-256 before accepting it.
2. The three private model copies occupy 2,567,276,160 bytes (2.39 GiB). While the browser copies also remain in Downloads, allow about 5.2 GB of free storage plus Android working space. Once all three appear installed, you can delete the browser copies. They are optional data files, independent of APK updates.
3. Tap **Generate 6-second draft**, enter a description, set the seed and key, and optionally supply lyrics. Keep the app visible while generating. Tap **Cancel** to stop. When Android reports severe heat or memory pressure, the app ends the job.
4. Preview the saved draft in Sound Lab. **Make a longer take** reuses the prompt, lyrics, seed, tempo and key for a separate 12- or 24-second render. A longer take can differ from the short draft. Both remain available for editing.

The model runs locally. Generation time and supported lengths depend on available memory and cooling. Full-song vocal generation, selective regeneration and stem separation remain outside this release. **Home → Producer mode → Run device audio check** reports the tablet's audio configuration.

## Build from source

On Linux x86-64, use JDK 21, CMake 3.31+, curl, Python 3, Bash, Android API 36, Build Tools 36.0.0 and NDK 28.2.13676358 (r28c).

```sh
sdkmanager 'platforms;android-36' 'build-tools;36.0.0' 'ndk;28.2.13676358'
export ANDROID_SDK_ROOT=/path/to/android-sdk
export JAVA_HOME=/path/to/jdk-21
scripts/test-core.sh
scripts/build-apk.sh
adb install -r build/gpt-music-studio.apk
```

If you unpack the SDK archives manually, point `RICO_BUILD_TOOLS` and `RICO_NDK` at their extracted directories. The first build downloads two pinned, checksum-verified source archives and caches them under build/native. Later builds can run offline with that cache and the platform tools. It generates a development key in `build/development.p12` if needed. For stable signed builds, supply `RICO_KEYSTORE`, `RICO_KEY_ALIAS` and `RICO_STORE_PASSWORD` from your own signing configuration. Keep the signing key private and outside source control. To create an emulator build, set `RICO_ABIS='arm64-v8a x86_64'` and `RICO_APK=build/rico-emulator.apk`.

Run `scripts/test-android-project.sh` with ADB connected to a test device to exercise Android's storage and rendering runtime. Set `ANDROID_SERIAL` when multiple devices are connected. The test puts its inputs in an isolated temporary device directory and pulls its WAV to `build/android-project-fixture.wav`.

The [Android verification workflow](https://github.com/stevenaguiar2021-cyber/rico-music-studio-2.0/actions/workflows/android.yml) uses a disposable accelerated Android 16 emulator. Its APKs use a runner-generated test key. For upgrades on your tablet, use the development APK linked from the GitHub release.

See [ARCHITECTURE.md](ARCHITECTURE.md), [VERIFICATION.md](VERIFICATION.md), [CHECKPOINT.md](CHECKPOINT.md) and [THIRD_PARTY_NOTICES](THIRD_PARTY_NOTICES).
