# SPDX-License-Identifier: Apache-2.0
"""Shared state and helpers of the codec differential corpus generator (see generate_corpus.py).

Holds the reference verdicts (`verdict_d`, `verdict_s`), the case registry (`add`, `CASES`, `TEXTS`, `SEEN`), the
frame builders (`dump`, `render`, `raw`, `with_body`, `sized`, `Recipe`) and the fixture readers. The group modules
(corpus_shape, corpus_size, corpus_text, corpus_keywords) import from here and register cases with `add`.
"""

from __future__ import annotations

import copy
import json
import re
from pathlib import Path

from jsonschema import Draft202012Validator

import glasses.envelope as E
import glasses.envelope_rules as R
from glasses.envelope import FrameRejected, decode

ROOT = Path.cwd()
FIX = ROOT / "protocol" / "fixtures"
SCHEMA = json.loads((ROOT / "protocol" / "envelope.schema.json").read_text(encoding="utf-8"))
V = Draft202012Validator(SCHEMA)

DIRECTION = "direction-sentinel"
E._RULE_ERRORS[DIRECTION] = E.InvalidFrame  # type: ignore[index]
_REAL_VIOLATION = R.violation


def _s2d_violation(frame, *, from_device):
    if frame["type"] in R.D2S_ONLY:
        return DIRECTION
    return _REAL_VIOLATION(frame, from_device=False)


def verdict_d(text: str) -> str:
    E.violation = _REAL_VIOLATION
    try:
        decode(text, V)
        return "ok"
    except FrameRejected as caught:
        return caught.code
    except BaseException as caught:  # noqa: BLE001
        return "CRASH:" + type(caught).__name__


def verdict_s(text: str) -> str:
    E.violation = _s2d_violation  # type: ignore[assignment]
    try:
        decode(text, V)
        return "ok"
    except FrameRejected as caught:
        return caught.code
    except BaseException as caught:  # noqa: BLE001
        return "CRASH:" + type(caught).__name__
    finally:
        E.violation = _REAL_VIOLATION


# ---------------------------------------------------------------------------------------------------- building blocks
RUN = re.compile(r"(.{1,6}?)\1{30,}", re.S)
CASES: list[dict] = []
TEXTS: list[str] = []
SEEN: set[str] = set()


class Recipe:
    def __init__(self, head: str, fill: str, count: int, tail: str = "") -> None:
        self.head, self.fill, self.count, self.tail = head, fill, count, tail

    def text(self) -> str:
        return self.head + self.fill * self.count + self.tail


def u8(text: str) -> int:
    return len(text.encode("utf-8", "surrogatepass"))


def segments(body: str) -> list[list]:
    """body as [[text, unit, count], ...]: text + unit*count each, so a long run is stored once."""
    parts: list[list] = []
    last = 0
    for found in RUN.finditer(body):
        unit = found.group(1)
        parts.append([body[last : found.start()], unit, (found.end() - found.start()) // len(unit)])
        last = found.end()
    parts.append([body[last:], "", 0])
    return parts


def add(group: str, name: str, text) -> None:
    body = text.text() if isinstance(text, Recipe) else text
    if body in SEEN:
        return
    SEEN.add(body)
    case: dict = {"g": group, "n": f"{group}/{name}", "d": verdict_d(body), "s": verdict_s(body)}
    if len(body) > 300:
        case["r"] = segments(body)
    else:
        case["t"] = body
    CASES.append(case)
    TEXTS.append(body)


def dump(obj, ascii_only: bool = False) -> str:
    return json.dumps(obj, ensure_ascii=ascii_only, separators=(",", ":"))


RAWS: list[str] = []


def raw(token: str) -> str:
    RAWS.append(token)
    return f"@@RAW{len(RAWS) - 1}@@"


def render(obj, ascii_only: bool = False) -> str:
    text = dump(obj, ascii_only)
    for index, token in enumerate(RAWS):
        text = text.replace(f'"@@RAW{index}@@"', token)
    return text


def fixture(kind: str, name: str) -> dict:
    return json.loads((FIX / kind / f"{name}.json").read_text(encoding="utf-8"))


def all_fixtures() -> list[tuple[str, str, str]]:
    found = []
    for kind in ("valid", "invalid", "codec-valid", "codec-invalid", "raw-invalid"):
        for path in sorted((FIX / kind).glob("*.json")):
            found.append((kind, path.stem, path.read_text(encoding="utf-8")))
    return found


def sized(frame_text: str, total: int, fill: str = " ") -> Recipe:
    size = u8(frame_text)
    assert size <= total, (size, total)
    return Recipe(frame_text, fill, total - size)


def with_body(base: dict, **changes) -> dict:
    out = copy.deepcopy(base)
    for key, value in changes.items():
        if value is ...:
            out["body"].pop(key, None)
        else:
            out["body"][key] = value
    return out


MSG_IN = fixture("valid", "msg.in")
PING = fixture("valid", "ping")


def set_at(root, path, value):
    node = root
    for step in path[:-1]:
        node = node[step]
    node[path[-1]] = value
