#!/usr/bin/env bash
# Downloads the narration voices and builds their pronouncing dictionary into the app.
# Run once from a fresh clone, before building WikiNarrator. Needs curl and Python 3.
set -euo pipefail
cd "$(dirname "$0")/.."

KITTEN=https://huggingface.co/KittenML/kitten-tts-2-mini/resolve/8e89ae2a718ee4bb893c67d67657e520e6112faf
MISAKI=https://raw.githubusercontent.com/hexgrad/misaki/fba1236595f2d2bf21d414ba6e57d25256afada3/misaki/data
ASSETS=app/src/main/assets/narration_kitten

TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT
mkdir -p "$ASSETS"
curl -fL -o "$ASSETS/model.onnx" "$KITTEN/kitten_tts_2_mini.onnx"
curl -fL -o "$ASSETS/vocab.json" "$KITTEN/vocab.json"
curl -fL -o "$ASSETS/g2p_config.json" "$KITTEN/g2p/g2p_bart_en_us/config.json"
curl -fL -o "$ASSETS/g2p.safetensors" "$KITTEN/g2p/g2p_bart_en_us/model.safetensors"
curl -fL -o "$TMP/voices.npz" "$KITTEN/voices_en.npz"
curl -fL -o "$TMP/cmu.json" "$KITTEN/g2p/cmu_misaki_us.json"
curl -fL -o "$TMP/gold.json" "$MISAKI/us_gold.json"
curl -fL -o "$TMP/silver.json" "$MISAKI/us_silver.json"
python3 scripts/build_lexicon.py "$TMP/gold.json" "$TMP/silver.json" "$TMP/cmu.json" "$TMP/voices.npz" "$ASSETS" otis eleanor
cp licenses/Apache-2.0.txt "$ASSETS/LICENSE-Apache-2.0.txt"
cp licenses/cmudict.txt "$ASSETS/LICENSE-cmudict.txt"
