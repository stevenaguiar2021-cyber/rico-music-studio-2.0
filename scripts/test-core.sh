#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
if [[ -n "${JAVA_HOME:-}" ]]; then export PATH="$JAVA_HOME/bin:$PATH"; fi
mkdir -p build
work=$(mktemp -d build/test.XXXXXX)
trap 'rm -rf "$work"' EXIT
javac --release 11 -d "$work" app/src/sonic/Sonic.java app/src/studio/rico/Audio.java tests/AudioTest.java \
    app/src/studio/rico/FinishingMidi.java tests/FinishingMidiTest.java
java -cp "$work" studio.rico.AudioTest build/beat-fixture.wav
java -cp "$work" studio.rico.FinishingMidiTest
javac --release 11 -d "$work" app/src/studio/rico/NeuralModel.java tests/NeuralModelTest.java
java -cp "$work" studio.rico.NeuralModelTest "$work"
