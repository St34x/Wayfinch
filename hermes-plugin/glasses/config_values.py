# SPDX-License-Identifier: Apache-2.0
"""Value rules of the plugin configuration that a schema cannot express, and building the config value.

A pure core module (``core-purity`` in ``.importlinter``; ``tools/quality/check_core_purity.py``): no I/O, no
``os``. The schema arrives as a parsed mapping.

* ``public_url`` is empty or a strict ``wss://`` URL, stored in normal form;
* ``state_dir``, ``signer.socket``, ``signer.public_dir`` and ``edge.socket`` are absolute paths without
  surrounding whitespace or control characters (or empty); the two sockets at most 107 bytes in UTF-8 and
  ``edge.socket`` without a ``..`` component; ``edge.user`` is never ``root``;
* ``weather.base_url`` is empty or ``https://`` + a host of ``glasses.weather.ALLOWED_HOSTS`` exactly, nothing else;
* keys the schema does not declare are dropped with a warning (``prune``); the warning names the key only when it
  is a key-like near-miss of a key at the same level, with a did-you-mean hint.
"""

from __future__ import annotations

import ipaddress
import re
from collections.abc import Callable, Iterable, Mapping
from dataclasses import replace
from typing import Any
from urllib.parse import urlsplit, urlunsplit

from .config_access import HERMES_AUTH_KEYS
from .config_core import (
    DEFAULTS,
    HERMES_EXTRA_KEYS,
    LANE_RE,
    MAX_LANES,
    MISSING,
    REPLY_QUOTE_MAX_CHARS_DEFAULT,
    VOICE_REGION_DEFAULT,
    AttachmentsConfig,
    GlassesConfig,
    ReplyChannelConfig,
    VoiceMintConfig,
    WeatherConfig,
    key_name,
    lookup,
    message,
    near_miss,
    relation_errors,
    schema_node,
    strip_lane_prefix,
    touched,
)
from .weather import base_url_ok

# One DNS label (public_url host); the whole name is at most 253 characters.
DNS_LABEL_RE = re.compile(r"[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")
PUBLIC_URL_SCHEMES = ("wss",)
USER_NAME_RE = re.compile(r"(?:[a-z_][a-z0-9_-]{0,31})?")  # = the pattern of ``edge.user``


def _is_clean_str(value: Any) -> bool:
    """A string without leading/trailing whitespace and without control/format characters."""
    return isinstance(value, str) and value == value.strip() and value.isprintable()


def _empty_or_abs_path(value: Any) -> bool:
    """Empty, or a clean absolute POSIX path: for a ``str`` this is exactly ``posixpath.isabs`` (a leading ``/``)."""
    return value in (None, "") or (_is_clean_str(value) and value.startswith("/"))


def _empty_or_socket_path(value: Any) -> bool:
    """``_empty_or_abs_path`` that also fits an ``AF_UNIX`` address: at most 107 bytes in UTF-8."""
    return value in (None, "") or (_empty_or_abs_path(value) and len(value.encode("utf-8", "surrogatepass")) <= 107)


def _empty_or_edge_socket(value: Any) -> bool:
    """``_empty_or_socket_path`` without a ``..`` component: the listener binds exactly the configured path."""
    return _empty_or_socket_path(value) and (not value or ".." not in value.split("/"))


def _edge_user(value: Any) -> bool:
    """A system user name other than ``root``; ``fullmatch`` also refuses the trailing newline a ``$`` admits."""
    return value is None or (isinstance(value, str) and value != "root" and USER_NAME_RE.fullmatch(value) is not None)


def _public_host(hostname: str) -> str | None:
    """Normalised host of ``public_url`` (lower-case DNS name or IP literal), or None if invalid."""
    try:
        addr = ipaddress.ip_address(hostname)
    except ValueError:
        addr = None
    if addr is not None:
        if addr.is_unspecified or (isinstance(addr, ipaddress.IPv6Address) and addr.scope_id):
            return None
        return f"[{addr.compressed}]" if addr.version == 6 else addr.compressed
    name = hostname.lower()
    if len(name) > 253 or not all(DNS_LABEL_RE.fullmatch(label) for label in name.split(".")):
        return None  # also refuses a trailing dot, empty labels and non-ASCII (use punycode)
    if name.replace(".", "").isdigit():
        return None  # all-numeric names are IPv4 shorthands (127.1), not DNS names
    return name


def normalise_public_url(value: Any) -> str | None:
    """``public_url`` in normal form (``wss://host[:port]/path``), ``""`` for unset, None if invalid.

    Strict: printable ASCII only, no whitespace anywhere (``urlsplit`` silently strips tab/CR/LF and
    surrounding spaces, but the raw value would go into the enrolment QR), scheme ``wss`` only, a
    host (DNS name or IP literal, not unspecified), no credentials, explicit port 1-65535, no query or
    fragment (a bare ``?``/``#`` is dropped). The default port 443 is removed, the host lower-cased.
    """
    if value == "":
        return ""
    if not isinstance(value, str) or not value or not all(0x21 <= ord(c) <= 0x7E for c in value):
        return None
    try:
        parts = urlsplit(value)
        port = parts.port  # raises ValueError for a non-numeric or out-of-range port
    except ValueError:
        return None
    if parts.scheme not in PUBLIC_URL_SCHEMES or not value.startswith(parts.scheme + "://"):
        return None
    if "@" in parts.netloc or parts.query or parts.fragment or parts.netloc.endswith(":"):
        return None
    if port is not None and not 1 <= port <= 65535:
        return None
    host = _public_host(parts.hostname or "")
    if host is None:
        return None
    netloc = host if port in (None, 443) else f"{host}:{port}"
    return urlunsplit((parts.scheme, netloc, parts.path or "/", "", ""))


def _valid_public_url(value: Any) -> bool:
    return normalise_public_url(value) is not None


ENV_NAME_RE = re.compile(r"[A-Z][A-Z0-9_]{0,63}")
# Names the mint child's env must not take from config: the adapter sets PATH and HOME itself, and LD_* / PYTHON*
# would load code into the child.
_RESERVED_ENV_RE = re.compile(r"PATH|HOME|LD_.*|PYTHON.*")


def _env_names(value: Any) -> bool:
    """A mapping whose every name is an env var name (``[A-Z][A-Z0-9_]{0,63}``) other than PATH, HOME, LD_*, PYTHON*."""
    if value is None:
        return True
    return isinstance(value, Mapping) and all(
        isinstance(name, str) and ENV_NAME_RE.fullmatch(name) and not _RESERVED_ENV_RE.fullmatch(name) for name in value
    )


def _lane_keys(value: Any) -> bool:
    """A mapping of at most ``MAX_LANES`` entries whose every key is a lane name (``LANE_RE``) and no value of which
    ends in a line feed (the schema pattern's ``$`` lets one trailing ``\\n`` through in Python's ``re``)."""
    if value is None:
        return True
    return (
        isinstance(value, Mapping)
        and len(value) <= MAX_LANES
        and all(isinstance(lane, str) and LANE_RE.fullmatch(lane) for lane in value)
        and not any(isinstance(text, str) and text.endswith("\n") for text in value.values())
    )


# Rules a schema cannot express, checked only where the schema found nothing.
SEMANTIC_RULES: tuple[tuple[tuple[str, ...], Callable[[Any], bool]], ...] = (
    (("edge", "socket"), _empty_or_edge_socket),
    (("edge", "user"), _edge_user),
    (("public_url",), _valid_public_url),
    (("state_dir",), _empty_or_abs_path),
    (("signer", "socket"), _empty_or_socket_path),
    (("signer", "public_dir"), _empty_or_abs_path),
    (("voice", "mint", "credentials_dir"), _empty_or_abs_path),
    (("voice", "mint", "home_dir"), _empty_or_abs_path),
    (("voice", "mint", "child_env"), _env_names),
    (("voice", "mint", "secret_env_files"), _env_names),
    (("weather", "base_url"), lambda value: value in (None, "") or base_url_ok(value)),
    (("agents", "name"), _lane_keys),
    (("agents", "about"), _lane_keys),
)


def semantic_errors(own: Mapping[str, Any], failed: set[str], schema: Mapping[str, Any]) -> dict[str, str]:
    """``path -> message`` for the rules above and the relations, where the schema found nothing."""
    found: dict[str, str] = {}
    for keys, ok in SEMANTIC_RULES:
        path = ".".join(keys)
        value = lookup(own, keys)
        if value is not MISSING and not touched(path, failed) and not ok(value):
            found[path] = message(path, schema_node(schema, keys), value)
    found.update(relation_errors(own, failed | set(found), schema))
    return found


def _unknown(prefix: str, key: Any, known: Iterable[str]) -> str:
    close = near_miss(key, known)
    text = f"{prefix}{key_name(key, close)}: unknown key, ignored"
    return f"{text} — did you mean {prefix}{close}?" if close else text


def prune(raw: Mapping[Any, Any], node: Mapping[str, Any], prefix: str, warnings: list[str]) -> dict[Any, Any]:
    """Copy of *raw* with only the keys the schema *node* declares (recursively); the rest -> warnings."""
    props = node.get("properties", {})
    out: dict[Any, Any] = {}
    for key, value in raw.items():
        if key not in props:
            if prefix or key not in HERMES_EXTRA_KEYS | HERMES_AUTH_KEYS:
                warnings.append(_unknown(prefix, key, props))
        elif isinstance(value, Mapping) and "properties" in props[key]:
            out[key] = prune(value, props[key], f"{prefix}{key}.", warnings)
        else:
            out[key] = value
    return out


def build(own: Mapping[str, Any]) -> GlassesConfig:
    """The config value of a valid *own* mapping (pruned, no errors), defaults filled in."""
    v = {**DEFAULTS, **own}
    long_answers = {**DEFAULTS["long_answers"], **(v["long_answers"] or {})}
    signer = {**DEFAULTS["signer"], **(v["signer"] or {})}
    edge = {**DEFAULTS["edge"], **(v["edge"] or {})}
    meeting = v["meeting"] or {}
    voice = v["voice"] or {}
    agents = v["agents"] or {}
    return GlassesConfig(
        edge_socket=edge["socket"] or "",
        edge_user=edge["user"] or "",
        bridge_port=v["bridge_port"],
        state_dir=v["state_dir"] or None,
        public_url=normalise_public_url(v["public_url"]) or "",
        lanes=tuple(v["lanes"]),
        home_lane=strip_lane_prefix(v["home_lane"]),
        client_cert_header=v["client_cert_header"],
        client_cert_encoding=v["client_cert_encoding"],
        long_threshold=v["long_threshold"],
        answer_max_bytes=v["answer_max_bytes"],
        lanes_live_refresh=v["lanes_live_refresh"] is not False,
        long_answers_platform=long_answers.get("platform") or "",
        signer_socket=signer["socket"] or "",
        signer_user=signer["user"] or "",
        signer_public_dir=signer["public_dir"] or "",
        language_hints=tuple(meeting.get("language_hints") or ()),
        voice_token_ttl_s=voice.get("token_ttl_s") or VOICE_TOKEN_TTL_DEFAULT_S,
        voice_mint=_voice_mint(voice.get("mint") or {}),
        voice_stream_stt=voice.get("stream_stt") or "",
        voice_region=voice.get("region") or VOICE_REGION_DEFAULT,
        voice_stream_minutes_per_day=voice.get("stream_minutes_per_day") or VOICE_MINUTES_DEFAULT,
        weather=_weather(v["weather"] or {}),
        agent_names=tuple(sorted((agents.get("name") or {}).items())),
        agent_about=tuple(sorted((agents.get("about") or {}).items())),
        approval_ttl_s=v["approval_ttl_s"],
        attachments=_attachments(v["attachments"] or {}),
        reply_channel=_reply_channel(v["reply_channel"] or {}),
        reply_quote_max_chars=_quote_max_chars(v["reply"] or {}),
    )


def _quote_max_chars(reply: Mapping[str, Any]) -> int:
    """``reply.quote_max_chars`` of a valid config; absent or null = the default 500 (0 stays 0)."""
    value = reply.get("quote_max_chars")
    return REPLY_QUOTE_MAX_CHARS_DEFAULT if value is None else int(value)


def _reply_channel(rc: Mapping[str, Any]) -> ReplyChannelConfig:
    """``reply_channel`` of a valid config; an absent or null key takes the dataclass default ("" stays "")."""
    base = ReplyChannelConfig()

    def text(key: str) -> str:
        value = rc.get(key)
        return str(getattr(base, key)) if value is None else str(value)

    return ReplyChannelConfig(
        platforms=tuple(rc.get("platforms") or ()),
        turn_line=text("turn_line"),
        app_name=text("app_name"),
        stub_text=text("stub_text"),
        failed_text=text("failed_text"),
        app_copy=text("app_copy"),
    )


def _attachments(own: Mapping[str, Any]) -> AttachmentsConfig:
    """``attachments`` of a valid config; an absent or null key takes the dataclass default (0 stays 0)."""
    base = AttachmentsConfig()
    values = {key: own[key] for key in base.__dataclass_fields__ if own.get(key) is not None}
    return replace(base, **values)


VOICE_TOKEN_TTL_DEFAULT_S = 60
VOICE_MINUTES_DEFAULT = 0  # no daily limit unless the operator sets one


def _voice_mint(mint: Mapping[str, Any]) -> VoiceMintConfig:
    """``voice.mint`` of a valid config; an absent or null key takes the dataclass default."""
    base = VoiceMintConfig()
    return VoiceMintConfig(
        command=tuple(mint.get("command") or ()),
        child_env=tuple(sorted((mint.get("child_env") or {}).items())),
        credentials_dir=mint.get("credentials_dir") or "",
        credentials_dir_env=mint.get("credentials_dir_env") or base.credentials_dir_env,
        secret_env_files=tuple(sorted((mint.get("secret_env_files") or {}).items())),
        home_dir=mint.get("home_dir") or "",
        key_env=mint.get("key_env") or "",
        timeout_s=mint.get("timeout_s") or base.timeout_s,
        per_minute=mint.get("per_minute") or 0,
        per_hour=mint.get("per_hour") or 0,
    )


def _weather(weather: Mapping[str, Any]) -> WeatherConfig:
    """``weather`` of a valid config; an absent or null key takes the dataclass default (0 stays 0)."""
    base = WeatherConfig()

    def number(key: str, default: int) -> int:
        value = weather.get(key)
        return default if value is None else int(value)

    return WeatherConfig(
        enabled=base.enabled if weather.get("enabled") is None else bool(weather["enabled"]),
        base_url=weather.get("base_url") or "",
        cache_minutes=number("cache_minutes", base.cache_minutes),
        timeout_s=number("timeout_s", base.timeout_s),
        per_minute=number("per_minute", base.per_minute),
        per_hour=number("per_hour", base.per_hour),
    )
