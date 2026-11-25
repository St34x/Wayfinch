# SPDX-License-Identifier: Apache-2.0
"""Pure core of the plugin configuration: names, limits, value types and messages.

No I/O and no third-party import (a core module in ``.importlinter``): the schema arrives as a parsed mapping.
``glasses.config`` re-exports the public names and adds the shell (schema file, ``jsonschema``, logging,
``os.environ``); ``glasses.config_access`` holds the access-control rules and ``glasses.config_values`` the value rules
that need stdlib modules outside the core allowlist.
"""

from __future__ import annotations

import json
import re
from collections.abc import Iterable, Mapping
from dataclasses import dataclass, field
from typing import Any

PLATFORM_NAME = "glasses"

# Lane and platform names: the same rule as protocol/envelope.schema.json and config.schema.json
# $defs (contract tests in test_protocol_bounds.py / test_config_schema.py).
LANE_RE = re.compile(r"[a-z][a-z0-9_-]{0,31}")
PLATFORM_RE = LANE_RE
# Keys the gateway itself puts into PlatformConfig.extra at the pinned Hermes: not ours, never
# warned about (gateway/run_adapters.py:1912 group/thread_sessions_per_user;
# gateway/config_loader.py:162,380 ``_enabled_explicit``).
HERMES_EXTRA_KEYS = frozenset({"group_sessions_per_user", "thread_sessions_per_user", "_enabled_explicit"})
# = protocol welcome.lanes maxItems (protocol/envelope.schema.json; contract test_protocol_bounds.py).
MAX_LANES = 32

# msg.out byte budgets (UTF-8 bytes; protocol/README.md "Limits", checked by test_protocol_bounds.py).
MSG_OUT_TEXT_MAX_BYTES = 2_048
MSG_OUT_TEXT_LONGREF_MAX_BYTES = 512
LONG_FULLTEXT_MAX_BYTES = 4_096
# long_threshold counts characters; at most 4 UTF-8 bytes each, so a head below it always fits msg.out.text.
MAX_LONG_THRESHOLD = MSG_OUT_TEXT_MAX_BYTES // 4  # 512
# voice.region default: a name of glasses.stt.soniox_mint_worker.REGIONS (the one table of the provider hosts;
# test_voice_region.py pins this name, the schema's default and enum to it).
VOICE_REGION_DEFAULT = "us"
# approval_ttl_s default: how long an approval.request card can be answered (= the schema's default; a card always
# expires, fail closed: the schema allows 30-900 s and has no 'off' value).
APPROVAL_TTL_DEFAULT_S = 120
# reply.quote_max_chars default (= the schema's default): characters of a quoted message the plugin keeps.
REPLY_QUOTE_MAX_CHARS_DEFAULT = 500

# Equal to the schema's "default" values (test_config_schema.py).
DEFAULTS: dict[str, Any] = {
    "edge": {"socket": "", "user": ""},
    "bridge_port": 8766,
    "state_dir": None,
    "public_url": "",
    "lanes": ["assistant"],
    "home_lane": "assistant",
    "agents": {},
    "client_cert_header": "X-Client-Cert",
    "client_cert_encoding": "pem-urlescaped",
    "long_threshold": 280,
    "answer_max_bytes": 0,
    "approval_ttl_s": APPROVAL_TTL_DEFAULT_S,
    "lanes_live_refresh": True,
    "long_answers": {},
    "reply_channel": {},
    "reply": {},
    "signer": {"socket": "", "user": "", "public_dir": ""},
    "meeting": {},
    "voice": {},
    "weather": {},
    "attachments": {},
}


@dataclass(frozen=True)
class AttachmentsConfig:
    """``attachments``: the file store and the ``/files/`` routes (``glasses.file_store``, ``glasses.files_routes``).
    Every default is the schema's (spec ``attachments.md`` 4.1); 0 = off for each cap, the rate and the guard."""

    enabled: bool = True
    max_upload_bytes: int = 524_288_000  # 500 MiB per uploaded file (the edge example's 500m); 0 = no cap of ours
    max_download_bytes: int = 524_288_000  # 500 MiB per file from the agent; 0 = no cap
    ttl_hours: int = 24  # life of a file in our store (in and out); at least 1
    min_free_bytes: int = 1_073_741_824  # 1 GiB left free on the store's filesystem; 0 = no guard
    upload_bytes_per_s: int = 0  # optional read rate of an upload; 0 = off
    file_line: str = "File: {name}"
    failed_text: str = "Could not send the file {name}."


@dataclass(frozen=True)
class VoiceMintConfig:
    """``voice.mint``: how the temporary-key mint child is started (T1.165a). No secret value is held here: the
    credentials are read from files at spawn time (``secret_env_files``), never from this value."""

    command: tuple[str, ...] = ()
    child_env: tuple[tuple[str, str], ...] = ()
    credentials_dir: str = ""
    credentials_dir_env: str = "CREDENTIALS_DIRECTORY"
    secret_env_files: tuple[tuple[str, str], ...] = ()
    home_dir: str = ""
    key_env: str = ""  # "" = the default key env name of the voice.region (stt.soniox_mint_worker.REGIONS)
    timeout_s: int = 20
    per_minute: int = 0  # optional mint limit per 60 s, 0 = none (T1.452)
    per_hour: int = 0  # optional mint limit per 3600 s, 0 = none (T1.452)


@dataclass(frozen=True)
class WeatherConfig:
    """``weather``: the ``weather.request`` answer (Open-Meteo through the server; ``glasses.weather_answer``)."""

    enabled: bool = True
    base_url: str = ""  # "" = glasses.weather.DEFAULT_BASE_URL (the built-in host)
    cache_minutes: int = 30  # answers per rounded cell; 0 = no cache
    timeout_s: int = 5  # one HTTP attempt; one retry after a timeout, a network error or a 5xx
    per_minute: int = 10  # per device; 0 = no limit (a security limit against a flooding device: on by default)
    per_hour: int = 120  # per device; 0 = no limit


@dataclass(frozen=True)
class ReplyChannelConfig:
    """``reply_channel``: the offered list, the per-turn line and the app's texts (``glasses.reply_channel``)."""

    platforms: tuple[str, ...] = ()  # () = every offered platform; else only these (narrows, never widens)
    turn_line: str = (
        "Reply channel: {channel}. Your answers and hand-off results reach the operator there; when you say where "
        "a reply will come, name this channel."
    )  # "" = no line
    app_name: str = "the Wayfinch app"  # {channel} when the app is chosen
    stub_text: str = "Answer sent to {channel}."
    failed_text: str = "Could not send to {channel}; the answer is here."
    app_copy: str = "stub"  # stub | full


ECHO_MAX_CHARS = 64
# An unknown key is named in a message only when it is a near-miss of a schema key at the same level (see
# ``near_miss``) AND has this shape (1-32 characters, an ASCII letter first, then letters, '_' and '-', at most
# 2 digits); every schema key fits the shape (test_config_unknown_key_names.py).
_KEY_LIKE_RE = re.compile(r"[A-Za-z][A-Za-z0-9_-]{0,31}")
_KEY_LIKE_MAX_DIGITS = 2
# Near-miss: at most max(2, 20 % of the schema key's length) edits (insert, delete, replace, swap of two
# neighbours) after lower-casing and reading '-' as '_'. A RANDOM 16+ character token is never this close to a key; a
# printed name is at most 26 characters and has at most 4 characters that differ from a public schema key name.
NEAR_MISS_MIN_EDITS = 2
NEAR_MISS_SHARE_DIVISOR = 5  # 20 %
MISSING = object()


@dataclass(frozen=True)
class GlassesConfig:
    edge_socket: str
    edge_user: str
    bridge_port: int
    state_dir: str | None
    public_url: str
    lanes: tuple[str, ...]
    home_lane: str
    client_cert_header: str
    client_cert_encoding: str
    long_threshold: int
    long_answers_platform: str  # "" = none (no default platform)
    signer_socket: str
    signer_user: str
    signer_public_dir: str
    language_hints: tuple[str, ...] = ()  # meeting.language_hints (reserved; read by config check)
    voice_token_ttl_s: int = 60
    voice_mint: VoiceMintConfig = VoiceMintConfig()
    voice_stream_stt: str = ""  # "" = streaming off: every voice.session is refused not_configured
    voice_region: str = VOICE_REGION_DEFAULT  # voice.region: a name of stt.soniox_mint_worker.REGIONS
    voice_stream_minutes_per_day: int = 0  # 0 = no daily limit (the default); N = minted minutes per device and day
    answer_max_bytes: int = 0  # 0 = an answer goes out whole; N = cut to N UTF-8 bytes first
    lanes_live_refresh: bool = True  # a granted-lanes change in devices.json closes the open session 4410
    weather: WeatherConfig = WeatherConfig()
    # agents.name / agents.about: lane -> label / description for welcome.agents, sorted by lane (lane_agents)
    agent_names: tuple[tuple[str, str], ...] = ()
    agent_about: tuple[tuple[str, str], ...] = ()
    approval_ttl_s: int = APPROVAL_TTL_DEFAULT_S  # life of an approval.request card (30-900 s, no 'off' value)
    attachments: AttachmentsConfig = AttachmentsConfig()
    reply_channel: ReplyChannelConfig = ReplyChannelConfig()
    # reply.quote_max_chars: code points of a msg.in.replyTo quote kept (reply_quote); 0 = no cut of ours
    reply_quote_max_chars: int = REPLY_QUOTE_MAX_CHARS_DEFAULT

    @property
    def home_chat_id(self) -> str | None:
        return f"{PLATFORM_NAME}:{self.home_lane}" if self.home_lane else None


@dataclass
class CheckResult:
    config: GlassesConfig | None
    errors: list[str] = field(default_factory=list)
    warnings: list[str] = field(default_factory=list)


class ConfigError(ValueError):
    def __init__(self, errors: list[str]):
        self.errors = list(errors)
        super().__init__("invalid glasses config: " + "; ".join(self.errors))


class DependencyMissing(RuntimeError):
    """A Python module the plugin needs is not installed; the message names it (no traceback for users)."""

    def __init__(self, module: str):
        super().__init__(
            f"the Python module '{module}' is not installed in this Python — the glasses plugin "
            f"needs it; install it into the Hermes venv (pip install {module})"
        )


def _count(n: int, noun: str) -> str:
    return f"{n} {noun}" if n == 1 else f"{n} {noun}s"


def may_hold_credentials(text: str) -> bool:
    """``user:pass@host`` or ``scheme://`` shape: never shown in a message, a log line or an exception."""
    return "@" in text or "://" in text


def is_key_like(key: Any) -> bool:
    """A string of identifier shape (see ``_KEY_LIKE_RE``): no escape, look-alike, invisible or line-break character."""
    return (
        isinstance(key, str)
        and _KEY_LIKE_RE.fullmatch(key) is not None
        and sum(c.isdigit() for c in key) <= _KEY_LIKE_MAX_DIGITS
    )


def _fold(name: str) -> str:
    return name.lower().replace("-", "_")


def edit_distance(a: str, b: str, limit: int) -> int:
    """Edits (insert, delete, replace, swap of two neighbours) from *a* to *b*; ``limit + 1`` once it exceeds *limit*.

    Optimal string alignment distance; stops as soon as a whole row exceeds *limit*, so a long name costs little.
    """
    if abs(len(a) - len(b)) > limit:
        return limit + 1
    before: list[int] = []
    prev = list(range(len(b) + 1))
    for i in range(1, len(a) + 1):
        row = [i]
        for j in range(1, len(b) + 1):
            best = min(prev[j] + 1, row[j - 1] + 1, prev[j - 1] + (a[i - 1] != b[j - 1]))
            if i > 1 and j > 1 and a[i - 1] == b[j - 2] and a[i - 2] == b[j - 1]:
                best = min(best, before[j - 2] + 1)
            row.append(best)
        if min(row) > limit:
            return limit + 1
        before, prev = prev, row
    return min(prev[-1], limit + 1)


def near_miss(key: Any, known: Iterable[str]) -> str | None:
    """The schema key in *known* that string *key* is a near-miss of (closest first, then alphabetical), else None.

    Near-miss: at most max(``NEAR_MISS_MIN_EDITS``, len(known key) // ``NEAR_MISS_SHARE_DIVISOR``) edits after
    lower-casing both and reading '-' as '_' (``long-Treshold`` -> ``long_threshold``).
    """
    if not isinstance(key, str):
        return None
    folded = _fold(key)
    best: tuple[int, str] | None = None
    for name in sorted(known):
        limit = max(NEAR_MISS_MIN_EDITS, len(name) // NEAR_MISS_SHARE_DIVISOR)
        dist = edit_distance(folded, _fold(name), limit)
        if dist <= limit and (best is None or dist < best[0]):
            best = (dist, name)
    return best[1] if best else None


def key_name(key: Any, close: str | None = None) -> str:
    """How an unknown key's name appears in a message: as written only for a key-like near-miss of a schema key.

    *close* is ``near_miss(key, <schema keys at that level>)``. Any other name (a pasted token, a URL, a line break or
    escape character, a name that resembles no schema key, a non-string key) is ``<an unknown key of N characters>``:
    no character of it is echoed, so it can neither leak a secret nor forge a line.
    """
    name = str(key)
    if close is not None and is_key_like(key):
        return name
    return f"<an unknown key of {_count(len(name), 'character')}>"


def describe(value: Any, echo: bool) -> str:
    """How a value appears in a message: scalars as JSON, a string only when *echo*, else its shape."""
    if value is None or isinstance(value, (bool, int, float)):
        return json.dumps(value)
    if isinstance(value, str):
        if not echo or may_hold_credentials(value):
            return f"a string of {_count(len(value), 'character')}"
        shown = json.dumps(value[:ECHO_MAX_CHARS])
        return shown if len(value) <= ECHO_MAX_CHARS else shown + "..."
    if isinstance(value, list):
        return f"a list of {_count(len(value), 'item')}"
    if isinstance(value, Mapping):
        return f"a mapping with {_count(len(value), 'key')}"
    return f"a value of type {type(value).__name__}"


def _repeated(items: Any) -> str:
    """The first repeated item of a list, for ``uniqueItems`` messages."""
    for i, item in enumerate(items):
        if item in items[:i]:
            return f"{describe(item, True)} twice"
    return describe(items, True)


def message(path: str, node: Mapping[str, Any], value: Any, kind: str = "") -> str:
    """``<path>: <problem> (got <value>) — <hint>`` from the schema *node*; *kind* picks an ``x-errors`` text."""
    problem = node.get("x-errors", {}).get(kind) or node.get("x-error", "is not valid")
    echo = bool(node.get("x-echo"))
    got = _repeated(value) if kind == "uniqueItems" and echo else describe(value, echo)
    text = f"{path}: {problem} (got {got})"
    hint = node.get("x-hint")
    return f"{text} — {hint}" if hint else text


def path_str(parts: Iterable[Any]) -> str:
    out = ""
    for part in parts:
        out += f"[{part}]" if isinstance(part, int) else (f".{part}" if out else str(part))
    return out


def schema_node(schema: Mapping[str, Any], keys: tuple[str, ...]) -> Mapping[str, Any]:
    node = schema
    for key in keys:
        node = node["properties"][key]
    return node


def lookup(own: Mapping[str, Any], keys: tuple[str, ...]) -> Any:
    value: Any = own
    for key in keys:
        if not isinstance(value, Mapping) or key not in value:
            return MISSING
        value = value[key]
    return value


def touched(path: str, failed: Iterable[str]) -> bool:
    """*path*, a parent or a child of it already has a message."""
    return any(f == path or f.startswith((path + ".", path + "[")) or path.startswith(f + ".") for f in failed)


def strip_lane_prefix(value: str) -> str:
    prefix = PLATFORM_NAME + ":"
    return value[len(prefix) :] if value.startswith(prefix) else value


def relation_errors(own: Mapping[str, Any], failed: set[str], schema: Mapping[str, Any]) -> dict[str, str]:
    """``home_lane`` and every key of ``agents.name`` / ``agents.about`` are one of ``lanes`` unless ``lanes`` is
    ``[]``."""
    v = {**DEFAULTS, **own}
    found: dict[str, str] = {}
    if touched("lanes", failed) or touched("home_lane", failed):
        return found
    home = strip_lane_prefix(v["home_lane"])
    if v["lanes"] and home and home not in v["lanes"]:
        found["home_lane"] = message("home_lane", schema_node(schema, ("home_lane",)), v["home_lane"], "x-in-lanes")
    for keys in (("agents", "name"), ("agents", "about")):
        path, texts = ".".join(keys), lookup(own, keys)
        if v["lanes"] and isinstance(texts, Mapping) and not touched(path, failed) and set(texts) - set(v["lanes"]):
            found[path] = message(path, schema_node(schema, keys), texts, "x-in-lanes")
    return found


def approval_ttl_warning(ttl_s: int, approvals_timeout: int) -> str | None:
    """The ``config check --live`` warning when an approval card (``approval_ttl_s``) outlives a routed profile's
    ``approvals.timeout`` (Hermes then denies before the card expires); None otherwise. No number is shown: the
    timeout may come from an environment reference. A timeout of 0 or less is an error of its own."""
    if not 0 < approvals_timeout < ttl_s:
        return None
    return (
        f"{PLATFORM_NAME}.approval_ttl_s is longer than approvals.timeout — Hermes denies the request before its "
        f"card on the phone expires; set approval_ttl_s to at most approvals.timeout"
    )


def is_long(text: str, threshold: int) -> bool:
    """True when *text* goes to the long-answer platform: more than *threshold* characters, or more
    UTF-8 bytes than ``msg.out.text`` holds (byte backstop; lone surrogates count 3 bytes). Shape rules
    (tables, code, images) are the router's (T1.41)."""
    return len(text) > threshold or len(text.encode("utf-8", "surrogatepass")) > MSG_OUT_TEXT_MAX_BYTES


def extra_of(platform_config: Any) -> Any:
    """``extra`` of a Hermes ``PlatformConfig`` (or of a plain dict with an ``extra`` key)."""
    if isinstance(platform_config, Mapping):
        return platform_config.get("extra")
    return getattr(platform_config, "extra", None)
