#!/usr/bin/env bash
# Downloads the two narration voices and the sherpa-onnx runtime into the app.
# Run once from a fresh clone, then scripts/build_phonon_library.sh, before building WikiNarrator.
set -euo pipefail
cd "$(dirname "$0")/.."

SHERPA_VERSION=2.0.1
SUPERTONIC=sherpa-onnx-supertonic-tts-int8-2026-03-06
SHERPA_RELEASES=https://github.com/k2-fsa/sherpa-onnx/releases/download
PHONON=https://huggingface.co/gradium/phonon-31m-en/resolve/8f7a37c94a4c58b04c8287300c53f11d2e208eae
SUPERTONIC_ASSETS=app/src/main/assets/narration
PHONON_ASSETS=app/src/main/assets/narration_phonon

mkdir -p app/libs "$SUPERTONIC_ASSETS" "$PHONON_ASSETS"
curl -fL -o "app/libs/sherpa-onnx-static-link-onnxruntime-$SHERPA_VERSION.aar" \
    "$SHERPA_RELEASES/v$SHERPA_VERSION/sherpa-onnx-static-link-onnxruntime-$SHERPA_VERSION.aar"

TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT
curl -fL "$SHERPA_RELEASES/tts-models/$SUPERTONIC.tar.bz2" | tar xj -C "$TMP"
cp "$TMP/$SUPERTONIC"/{duration_predictor.int8.onnx,text_encoder.int8.onnx,vector_estimator.int8.onnx,vocoder.int8.onnx,tts.json,unicode_indexer.bin,voice.bin} "$SUPERTONIC_ASSETS/"
# The Supertonic model's license travels with the model.
cp licenses/supertonic-model-OpenRAIL-M.txt "$SUPERTONIC_ASSETS/LICENSE-OpenRAIL-M.txt"

for file in config.json tokenizer.json model.q8.gguf default-voice.safetensors; do
    curl -fL -o "$PHONON_ASSETS/$file" "$PHONON/$file"
done
