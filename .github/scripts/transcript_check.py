#!/usr/bin/env python3
"""Compares a transcript VREC wrote with what was really said, and prints how fast it was."""
import json
import re
import sys
from difflib import SequenceMatcher


def words(text):
    return re.sub(r"[^a-z ]", " ", text.lower().replace("’", "").replace("'", "")).split()


def errors(said, written):
    row = list(range(len(written) + 1))
    for i, a in enumerate(said, 1):
        previous, row[0] = row[0], i
        for j, b in enumerate(written, 1):
            previous, row[j] = row[j], min(row[j] + 1, row[j - 1] + 1, previous + (a != b))
    return row[-1]


def one_language(code, path):
    """The recording repeats the same words, so its first lines must read like its last ones."""
    transcript = json.load(open(path))
    lines = [line[2] for line in transcript["lines"]]
    third = len(lines) // 3
    first, last = lines[:third], lines[-third:]
    alike = [max(SequenceMatcher(None, words(a), words(b)).ratio() for b in last) for a in first]
    share = sum(value >= 0.6 for value in alike) / max(len(alike), 1)
    print(f"::notice title=Language::saved as '{transcript['language']}', {len(lines)} lines, "
          f"{share:.0%} of the first third reads like the last third; first: {first[0][:90]!r}; last: {last[-1][:90]!r}")
    if transcript["language"] != code or share < 0.6 or not transcript["complete"] or transcript.get("failure"):
        sys.exit("The transcript mixes languages or kept the old one")


if sys.argv[1] == "--one-language":
    one_language(*sys.argv[2:4])
    sys.exit()

name, path, limit, repeats, reference = sys.argv[1], sys.argv[2], float(sys.argv[3]), int(sys.argv[4]), sys.argv[5]
transcript = json.load(open(path))
written = words(" ".join(line[2] for line in transcript["lines"]))
said = words(reference) * repeats
rate = errors(said, written) / len(said)
seconds, work = transcript["durationMs"] / 1000, transcript["workMs"] / 1000
print(f"::notice title=Transcript of {name}::{len(said)} words said, {rate:.1%} wrong; "
      f"{seconds:.0f} s of audio took {work:.1f} s ({seconds / max(work, 0.1):.1f}x real time), model {transcript['model']}")
starts = [line[0] for line in transcript["lines"]]
if not transcript["complete"] or transcript.get("failure"):
    sys.exit(f"{name}: not finished: {transcript.get('failure')}")
if starts != sorted(starts):
    sys.exit(f"{name}: lines are out of order")
if rate > limit:
    sys.exit(f"{name}: too many wrong words: {' '.join(written)[:600]}")
