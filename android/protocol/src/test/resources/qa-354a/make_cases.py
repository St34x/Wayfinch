# SPDX-License-Identifier: Apache-2.0
"""QA T1.354a: writes ``cases.json``, the one oracle both codecs are held to (server: hermes-plugin/tests/test_qa_t1_354a_*.py,
phone: CodecQaApprovalRequestParityTest.kt). Every case is a complete S->D ``approval.request`` frame text and the verdict
the SPEC (T1.354a AC-01..AC-05, T1.350 allowlist limits) demands: ``ok`` or ``refuse``. Written from the task text, not from
the Developer's tests. Run: ``python make_cases.py`` (stdlib only); the output is committed.
"""

from __future__ import annotations

import json
from pathlib import Path
from typing import Any

HERE = Path(__file__).resolve().parent
BIDI = ["\u061c", "\u200e", "\u200f", "\u202a", "\u202b", "\u202c", "\u202d", "\u202e", "\u2066", "\u2067", "\u2068", "\u2069"]
EMOJI = "\U0001f600"  # 4 UTF-8 bytes, one code point, 12 bytes when escaped as a surrogate pair

BASE_BODY: dict[str, Any] = {
    "approvalId": "appr-q1",
    "source": "hermes",
    "summary": "Run: ls -la",
    "choices": ["deny", "once"],
    "expiresAt": "2026-10-03T18:00:00Z",
}
MISSING = object()


def frame(body: dict[str, Any]) -> dict[str, Any]:
    return {"v": 1, "id": "01JABCDEFGHJKMNPQRSTVWXYZ0", "type": "approval.request", "ts": "2026-10-03T18:00:00Z", "body": body, "seq": 7}


cases: list[dict[str, Any]] = []


def add(name: str, ac: str, verdict: str, **changes: Any) -> None:
    body = dict(BASE_BODY)
    for key, value in changes.items():
        if value is MISSING:
            body.pop(key)
        else:
            body[key] = value
    cases.append({"n": name, "ac": ac, "expect": verdict, "t": json.dumps(frame(body), ensure_ascii=False, separators=(",", ":"))})


# --- accepted ---------------------------------------------------------------------------------------------------
add("ok/base", "AC-05", "ok")
add("ok/choices-deny-only", "AC-01", "ok", choices=["deny"])
add("ok/choices-once-deny", "AC-01", "ok", choices=["once", "deny"])
add(
    "ok/all-allowlisted-fields", "AC-04", "ok", profile="dev", tool="terminal", forText="run the tests", cwd="/srv/p",
    requestedAt="2026-10-03T17:58:00Z", detail="make test",
)
add("ok/profile-32", "AC-04", "ok", profile="a" + "b" * 31)
add("ok/profile-charset", "AC-04", "ok", profile="w0rk_x-y")
add("ok/tool-64", "AC-04", "ok", tool="T" + "x" * 63)
add("ok/tool-charset", "AC-04", "ok", tool="mcp.server-tool_x9")
add("ok/forText-200-ascii", "AC-04", "ok", forText="x" * 200)
add("ok/forText-100-cyrillic-200B", "AC-04", "ok", forText="ж" * 100)
add("ok/forText-50-emoji-200B", "AC-04", "ok", forText=EMOJI * 50)
add("ok/cwd-512-ascii", "AC-04", "ok", cwd="/" * 512)
add("ok/cwd-256-cyrillic-512B", "AC-04", "ok", cwd="ж" * 256)
add("ok/cwd-128-emoji-512B", "AC-04", "ok", cwd=EMOJI * 128)
add("ok/requestedAt-leap-day", "AC-04", "ok", requestedAt="2028-02-29T00:00:00Z")
add("ok/requestedAt-offset", "AC-04", "ok", requestedAt="2026-10-03T17:58:00+01:00")
add("ok/requestedAt-fraction-offset-14", "AC-04", "ok", requestedAt="2026-10-03T17:58:00.123456789+14:00")

# --- AC-01 deny required -------------------------------------------------------------------------------------------
for label, offer in [
    ("once-only", ["once"]), ("empty", []), ("deny-twice", ["deny", "deny"]), ("Deny-capital", ["Deny"]), ("DENY", ["DENY", "once"]),
    ("deny-space", ["deny "]), ("deny-string", "deny"), ("null", None), ("deny-null-item", ["deny", None]), ("deny-number", [1]),
    ("three", ["deny", "once", "once"]),
]:
    add(f"refuse/choices/{label}", "AC-01", "refuse", choices=offer)
add("refuse/choices/missing", "AC-01", "refuse", choices=MISSING)

# --- AC-03 always / session ------------------------------------------------------------------------------------------
for label, offer in [
    ("always-only", ["always"]), ("session-only", ["session"]), ("deny-always", ["deny", "always"]), ("always-deny", ["always", "deny"]),
    ("deny-session", ["deny", "session"]), ("deny-once-always", ["deny", "once", "always"]), ("deny-once-session", ["deny", "once", "session"]),
    ("once-always", ["once", "always"]), ("deny-Always", ["deny", "Always"]), ("deny-all", ["deny", "all"]),
]:
    add(f"refuse/choices/{label}", "AC-03", "refuse", choices=offer)

# --- AC-02 source ------------------------------------------------------------------------------------------------------
for value in ["phone_skill", "root_side", "rule_of_two", "notify", "", "Hermes", "HERMES", "hermes ", " hermes", "hermes\n", "hermes\u200b", ["hermes"], None, 1, True, {}]:
    add(f"refuse/source/{json.dumps(value, ensure_ascii=True)}", "AC-02", "refuse", source=value)
add("refuse/source/missing", "AC-02", "refuse", source=MISSING)

# --- AC-04 allowlist / patterns / limits ------------------------------------------------------------------------------
for key in ["reason", "env", "argv_full", "preview", "agent", "always", "Source", "cwd2", "forMsgId", "forText ", "command", "choice"]:
    add(f"refuse/extra-field/{key}", "AC-04", "refuse", **{key: "x"})
add("refuse/extra-field/object", "AC-04", "refuse", extra={"a": 1})

for value in ["Dev", "1dev", "_dev", "-dev", "dev asks", "a.b", "a/b", "dev\n", "dev\r", "dev\u2028", "dev\u2029", "dev\u0085", "d\u00e9v", "a\u0663", "\u25c6root_side", "", "d" * 33, None, 5, ["dev"]]:
    add(f"refuse/profile/{json.dumps(value, ensure_ascii=True)}", "AC-04", "refuse", profile=value)
for value in ["", "1x", "_x", ".x", "a b", "a;b", "a/b", "a$b", "tool\n", "tool\r", "tool\u2028", "t\u00e9", "t" * 65, None, 5]:
    add(f"refuse/tool/{json.dumps(value, ensure_ascii=True)}", "AC-04", "refuse", tool=value)

add("refuse/forText/empty", "AC-04", "refuse", forText="")
add("refuse/forText/201-ascii", "AC-04", "refuse", forText="x" * 201)
add("refuse/forText/101-cyrillic-202B", "AC-04", "refuse", forText="ж" * 101)
add("refuse/forText/51-emoji-204B", "AC-04", "refuse", forText=EMOJI * 51)
add("refuse/forText/number", "AC-04", "refuse", forText=5)
add("refuse/cwd/empty", "AC-04", "refuse", cwd="")
add("refuse/cwd/513-ascii", "AC-04", "refuse", cwd="/" * 513)
add("refuse/cwd/257-cyrillic-514B", "AC-04", "refuse", cwd="ж" * 257)
add("refuse/cwd/129-emoji-516B", "AC-04", "refuse", cwd=EMOJI * 129)
add("refuse/cwd/number", "AC-04", "refuse", cwd=5)
for ch in BIDI:
    tag = f"U+{ord(ch):04X}"
    add(f"refuse/bidi/forText/{tag}", "AC-04", "refuse", forText=f"run {ch}tests")
    add(f"refuse/bidi/cwd/{tag}", "AC-04", "refuse", cwd=f"/srv/{ch}x")
    add(f"refuse/bidi/summary/{tag}", "AC-04", "refuse", summary=f"Run: {ch}ls")
    add(f"refuse/bidi/detail/{tag}", "AC-04", "refuse", detail=f"cd {ch}x")
add("refuse/summary/301-ascii", "AC-04", "refuse", summary="x" * 301)
add("refuse/detail/4001-ascii", "AC-04", "refuse", detail="x" * 4001)

for value in [
    "2026-10-03 17:58:00", "2026-10-03T17:58:00", "2026-10-03T17:58:00+24:00", "2026-10-03T17:58:00+14:01", "2026-10-03T17:58:60Z", "2026-04-31T00:00:00Z", "2026-10-03T17:58:00.Z", "2026-10-03T17:58:00.1234567890Z", "2026-10-03T17:58:00z", "2026-10-03", "", "yesterday",
    "2026-13-01T00:00:00Z", "2026-00-10T00:00:00Z", "2026-10-00T00:00:00Z", "2026-10-32T00:00:00Z", "2026-10-03T25:00:00Z",
    "2026-10-03T17:60:00Z", "2027-02-29T10:00:00Z", "2100-02-29T10:00:00Z", 1788451080, None, True, ["2026-10-03T17:58:00Z"],
]:
    add(f"refuse/requestedAt/{json.dumps(value, ensure_ascii=True)}", "AC-04", "refuse", requestedAt=value)

# --- the old frames (before T1.354a) are refused now, on both sides ---------------------------------------------------
old_once = dict(BASE_BODY, choices=["once"])
cases.append({"n": "refuse/old/once-only-with-source", "ac": "AC-01", "expect": "refuse", "t": json.dumps(frame(old_once), separators=(",", ":"))})
old = {k: v for k, v in BASE_BODY.items() if k != "source"}
for label, offer in [("once-deny", ["once", "deny"]), ("once", ["once"])]:
    cases.append({"n": f"refuse/old/no-source-{label}", "ac": "AC-02", "expect": "refuse", "t": json.dumps(frame(dict(old, choices=offer)), separators=(",", ":"))})

# --- worst-case frame, every free-text field maximal and written escaped (ensure_ascii) -------------------------------
worst = dict(
    BASE_BODY, profile="p" * 32, tool="t" * 64, requestedAt="2026-10-03T17:58:00Z",
    summary=EMOJI * 75, detail=EMOJI * 1000, forText=EMOJI * 50, cwd=EMOJI * 128,
)
text = json.dumps(frame(worst), ensure_ascii=True, separators=(",", ":"))
assert len(text.encode()) < 65536, len(text)
cases.append({"n": "ok/worst-case-escaped-by-byte-limits", "ac": "AC-05", "expect": "ok", "t": text})
control = "\x01"  # 1 byte, 6 bytes escaped: the byte limits allow 6x amplification
worst = dict(BASE_BODY, summary=control * 300, detail=control * 4000, forText=control * 200, cwd=control * 512)
text = json.dumps(frame(worst), ensure_ascii=True, separators=(",", ":"))
assert len(text.encode()) < 65536, len(text)
cases.append({"n": "ok/worst-case-escaped-control-chars", "ac": "AC-05", "expect": "ok", "t": text})

(HERE / "cases.json").write_text(json.dumps(cases, ensure_ascii=True, indent=0, separators=(",", ":")).replace("},{", "},\n{") + "\n", encoding="utf-8")
print(len(cases), "cases")
