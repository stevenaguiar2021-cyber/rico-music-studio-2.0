# RICO Music Studio

An offline Android studio development build for ARM64 tablets. Record or import sounds, edit them non-destructively, play them on pads, build a beat and export a stereo WAV. The app has no account, network permission, service or model download requirement.

## Install on a Samsung tablet

1. Download the ARM64 APK from the [GitHub releases page](https://github.com/stevenaguiar2021-cyber/rico-music-studio-2.0/releases), save it to Downloads and open it in **My Files**.
2. If Android asks, enable **Install unknown apps** temporarily for the app opening the APK, then tap **Install**.
3. Open **RICO Music Studio**. Allow microphone access when you record. WAV import and beat creation work independently of the microphone permission.

Requires Android 9 or newer and a 64-bit ARM Android runtime. This is a development-signed build. An update must use the same package ID, signing key and an equal or higher version code. If the key changes, Android may require an uninstall, which deletes private projects. Export important audio before replacing the app. The APK has no built-in project backup or cross-device restore.

## Make a track

- **Create Music** adds a seeded procedural instrumental groove. Choose Pocket or Half-time.
- **Record Anything** records up to 60 seconds. Stop to save to the project library. You can also import a mono or stereo 16-bit PCM WAV up to 60 seconds at 8–96 kHz.
- In **Sound Lab**, preview the original, trim or split it, apply fades or a preset, and preview the edit. Use **Assign to pad** to play it in **Beats**, or **Add to arrangement** to layer it on the mix.
- In **Beats**, choose one of 16 pads and toggle its 16 steps. Adjust tempo or tap it in. The one-bar pattern repeats for the project length.
- In **Arrange**, place clips by bar, balance levels, mute and duplicate layers, then use **Save WAV** or **Share WAV**. Select an on-device folder in the Android picker for an offline save.
- Switch to **Producer mode** for swing, variation, linked speed/pitch, echo, saturation, compression and region panning. The **Run device audio check** action on Home reports stream rate, burst size, buffer size and xrun counters.

**Magic Edit** recognizes a small set of local commands such as “warm up my voice”, “reverse this clip”, “add echo” and “slow down this section”. It shows the mapped operation and lets you preview before applying it. The app uses local procedural composition. The neural feasibility tool is a separate engineering experiment.

## Build from source

On Linux x86-64, use JDK 21, Python 3, Bash, Android API 36, Build Tools 36.0.0 and NDK 28.2.13676358 (r28c).

```sh
sdkmanager 'platforms;android-36' 'build-tools;36.0.0' 'ndk;28.2.13676358'
export ANDROID_SDK_ROOT=/path/to/android-sdk
export JAVA_HOME=/path/to/jdk-21
scripts/test-core.sh
scripts/build-apk.sh
adb install -r build/rico-music-studio.apk
```

If you unpack the SDK archives manually, point `RICO_BUILD_TOOLS` and `RICO_NDK` at their extracted directories. The build has no package registry phase and can run offline after the platform tools are present. It generates a development key in `build/development.p12` if needed. For stable signed builds, supply `RICO_KEYSTORE`, `RICO_KEY_ALIAS` and `RICO_STORE_PASSWORD` from your own signing configuration. Keep the signing key private and outside source control. To create an emulator build, set `RICO_ABIS='arm64-v8a x86_64'` and `RICO_APK=build/rico-emulator.apk`.

Run `scripts/test-android-project.sh` with ADB connected to a test device to exercise Android's storage and rendering runtime. Set `ANDROID_SERIAL` when multiple devices are connected. The test puts its inputs in an isolated temporary device directory and pulls its WAV to `build/android-project-fixture.wav`.

The [Android verification workflow](https://github.com/stevenaguiar2021-cyber/rico-music-studio-2.0/actions/workflows/android.yml) uses a disposable accelerated Android 16 emulator. Its APKs use a runner-generated test key. For upgrades on your tablet, use the development APK attached to the GitHub release.

See [ARCHITECTURE.md](ARCHITECTURE.md), [VERIFICATION.md](VERIFICATION.md), [CHECKPOINT.md](CHECKPOINT.md) and [THIRD_PARTY_NOTICES](THIRD_PARTY_NOTICES).
