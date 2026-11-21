# SPDX-License-Identifier: Apache-2.0
"""Generates the codec differential corpus: tricky frames and the verdict the Python reference gives each.

Run from the repository root with the dev venv:
    cd <repo root>; PYTHONDONTWRITEBYTECODE=1 PYTHONPATH=hermes-plugin <venv python> android/protocol/src/test/resources/codec-differential/generate_corpus.py android/protocol/src/test/resources/codec-differential/corpus.json

Reference verdicts (`d` = frame travels device -> server, `s` = server -> device), each "ok" or a refusal code:
  d: glasses.envelope.decode (the server's receiving codec, the only direction it decodes).
  s: the same decode pipeline with the sending side's rules: glasses.envelope_rules.violation(from_device=False) and the
     direction check of glasses.envelope_encode (a device-only type is refused as invalid_frame). Checked against
     glasses.envelope_encode.encode for every case whose text json.loads reads.

The generator is split by behaviour; this file is the entry point that runs the groups in a fixed order and writes the
corpus. Next to it: corpus_core.py (reference verdicts, case registry, frame builders), corpus_shape.py (fixtures,
mutations, depth, duplicate keys, unknown fields, seq), corpus_size.py (frame caps and byte limits), corpus_text.py
(surrogates, numbers, timestamps, bidi, lexical junk) and corpus_keywords.py (schema keyword boundaries). The group
modules are found through the script's own directory, so the command works from any cwd.
"""

from __future__ import annotations

import json
import sys
from pathlib import Path

from corpus_core import CASES, TEXTS, V, u8
from corpus_keywords import keywords_group
from corpus_shape import depth_group, duplicates_group, fixtures_group, mutations_group, seq_group, unknown_group
from corpus_size import caps_group, limits_group
from corpus_text import bidi_group, lexical_group, numbers_group, surrogates_group, timestamps_group

import glasses.envelope as E
from glasses.envelope_encode import EncodeRefused, encode


# ---------------------------------------------------------------------------------------------------------- main
def cross_check_encode() -> list[str]:
    """encode() (the real server sender) against the s-verdict, for texts that json.loads reads without duplicates."""
    off = []
    for case, text in zip(CASES, TEXTS, strict=True):
        if u8(text) > 65536:
            continue
        try:
            value = json.loads(text, object_pairs_hook=E.unique_keys)
        except (ValueError, RecursionError):
            continue
        if not isinstance(value, dict) or E._has_lone_surrogate(value):
            continue
        try:
            encode(value, V)
            got = "ok"
        except EncodeRefused:
            got = "refused"
        except BaseException as caught:  # noqa: BLE001
            got = "CRASH:" + type(caught).__name__
        # the size/depth guards come first in decode; encode starts with the schema. compare only plain accept/refuse
        want = "ok" if case["s"] == "ok" else "refused"
        if got != want and not case["s"].startswith(("frame_too", "invalid_json", "invalid_text")):
            off.append(f"{case['n']}: decode-pipeline s={case['s']} encode={got}")
    return off


def main() -> None:
    out = Path(sys.argv[1])
    for builder in (
        fixtures_group,
        mutations_group,
        depth_group,
        caps_group,
        limits_group,
        surrogates_group,
        duplicates_group,
        numbers_group,
        seq_group,
        timestamps_group,
        bidi_group,
        unknown_group,
        lexical_group,
        keywords_group,
    ):
        builder()
    off = cross_check_encode()
    crashes = [case["n"] for case in CASES if "CRASH" in case["d"] or "CRASH" in case["s"]]
    header = {
        "description": (
            "Differential corpus for the Kotlin frame codec (T1.18a QA). Each case is a frame text (t, or r = [[text, unit, count], ...] = text + unit*count, concatenated "
            "with the verdict of the Python reference codec: d = a frame the device sends "
            "(glasses.envelope.decode), s = a frame the server sends (the decode pipeline with the sending side's rules). "
            "Verdicts are 'ok' or the refusal code. Regenerate: see generate_corpus.py."
        ),
    }
    lines = [json.dumps(case, ensure_ascii=True, separators=(",", ":")) for case in CASES]
    out.write_text(
        '{"$comment":"SPDX-License-Identifier: Apache-2.0",\n"description":'
        + json.dumps(header["description"])
        + ',\n"cases":[\n'
        + ",\n".join(lines)
        + "\n]}\n",
        encoding="utf-8",
    )
    counts: dict[str, int] = {}
    for case in CASES:
        counts[case["g"]] = counts.get(case["g"], 0) + 1
    print("cases", len(CASES), counts)
    print("d verdicts", {v: sum(1 for c in CASES if c["d"] == v) for v in sorted({c["d"] for c in CASES})})
    print("s verdicts", {v: sum(1 for c in CASES if c["s"] == v) for v in sorted({c["s"] for c in CASES})})
    print("python crashes", crashes)
    print("encode cross-check differences", len(off))
    for line in off[:40]:
        print("  ", line)
    print("bytes", out.stat().st_size)


if __name__ == "__main__":
    main()
