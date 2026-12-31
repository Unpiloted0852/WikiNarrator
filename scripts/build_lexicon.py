#!/usr/bin/env python3
"""Merges the pronouncing dictionaries into the one file that PronunciationLexicon.kt searches, and
unpacks single voices from Kitten's voice file. Uses only Python's standard library.

    build_lexicon.py MISAKI_GOLD MISAKI_SILVER CMU_JSON VOICES_NPZ OUTPUT_DIR VOICE...
"""
import json
import struct
import sys
import zipfile

gold_path, silver_path, cmu_path, voices_path, out, *voices = sys.argv[1:]


def load(path):
    with open(path, encoding="utf-8") as f:
        return json.load(f)


gold, silver, cmu = load(gold_path), load(silver_path), load(cmu_path)


def cell(value):
    if isinstance(value, dict):
        value = "|".join(f"{tag}={sounds or ''}" for tag, sounds in value.items())
    return value or ""


words = {w for d in (gold, silver, cmu) for w in d if w and "\t" not in w and "\n" not in w}
with open(f"{out}/lexicon.tsv", "wb") as f:
    for word in sorted(words, key=lambda w: w.encode()):
        # Misaki's larger list is only consulted when the checked one lacks the word.
        cells = [cell(gold.get(word)), "" if word in gold else cell(silver.get(word)), cell(cmu.get(word))]
        f.write("\t".join([word, *cells]).rstrip("\t").encode() + b"\n")

with zipfile.ZipFile(voices_path) as z:
    for voice in voices:
        npy = z.read(f"{voice}.npy")
        assert npy[:6] == b"\x93NUMPY" and b"'<f4'" in npy[:128] and b"(510, 256)" in npy[:128], voice
        start = 10 + struct.unpack("<H", npy[8:10])[0]
        assert len(npy) - start == 510 * 256 * 4
        with open(f"{out}/{voice}.bin", "wb") as f:
            f.write(npy[start:])
