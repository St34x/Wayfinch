#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Example reply-channel sweep for Hermes Kanban cards (see README.md next to this file).

Keeps every open card of the router profile(s) subscribed to exactly ONE target, the chosen reply channel, in
notify+wake mode, so the router agent wakes there and answers in that channel. It talks to Hermes only through the
`hermes kanban` command line (`list --json`, `notify-list --json`, `notify-subscribe`, `notify-unsubscribe`).

Neutral example: no chat id, host name or profile name is built in. Settings (environment):
  SWEEP_ROUTER_PROFILES     comma-separated router profiles whose cards are swept (default: assistant)
  SWEEP_CHANNEL_FILE        the choice file (default: $HERMES_HOME/glasses/reply-channel.json, HERMES_HOME
                            defaulting to ~/.hermes); missing, unreadable or invalid = the app
  SWEEP_TARGET_<PLATFORM>   the chat id of the operator chat on <PLATFORM> (upper case), from YOUR server config;
                            a platform chosen without one falls back to the app
  SWEEP_NOTIFIER_<PLATFORM> profile whose gateway delivers on <PLATFORM>, GLASSES included (default: the lane name,
                            which is the profile name when the lane is routed to a profile of the same name)
  SWEEP_MAX_AGE_DAYS        only cards created in the last N days; 0 = every open card (default: 0)
  SWEEP_HERMES              the hermes command (default: hermes)
Use --dry-run to print what would change without changing anything.
"""

from __future__ import annotations

import json
import os
import re
import subprocess
import sys
import time
from dataclasses import dataclass
from pathlib import Path
from typing import Any

APP = "glasses"  # the platform id of the Wayfinch app chat: glasses:<lane>
MODE = "notify+wake"
TERMINAL = frozenset({"done", "archived", "failed", "cancelled"})
PLATFORM_RE = re.compile(r"^[a-z][a-z0-9_]{0,31}$")


@dataclass(frozen=True)
class Settings:
    routers: frozenset[str]
    targets: dict[str, str]  # platform -> chat id, from SWEEP_TARGET_<PLATFORM>
    channel: str  # the chosen channel id; APP = the Wayfinch app
    dry_run: bool


def log(line: str, *, err: bool = False) -> None:
    (sys.stderr if err else sys.stdout).write(f"sweep: {line}\n")


def hermes(args: list[str], dry_run: bool = False) -> str:
    cmd = [os.environ.get("SWEEP_HERMES", "hermes"), "kanban", *args]
    if dry_run:
        log("dry-run: " + " ".join(cmd))
        return ""
    return subprocess.run(cmd, check=True, capture_output=True, text=True).stdout  # noqa: S603 - argv list, no shell; command from SWEEP_HERMES


def chosen_channel() -> str:
    home = Path(os.environ.get("HERMES_HOME", str(Path.home() / ".hermes")))
    path = Path(os.environ.get("SWEEP_CHANNEL_FILE", str(home / "glasses" / "reply-channel.json")))
    try:
        data = json.loads(path.read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return APP
    if not isinstance(data, dict) or set(data) != {"platform"}:
        return APP
    platform = data["platform"]
    return platform if isinstance(platform, str) and PLATFORM_RE.match(platform) else APP


def load_settings(argv: list[str]) -> Settings:
    routers = os.environ.get("SWEEP_ROUTER_PROFILES", "assistant").split(",")
    prefix = "SWEEP_TARGET_"
    targets = {k[len(prefix) :].lower(): v for k, v in os.environ.items() if k.startswith(prefix) and v}
    return Settings(
        routers=frozenset(p.strip() for p in routers if p.strip()),
        targets=targets,
        channel=chosen_channel(),
        dry_run="--dry-run" in argv,
    )


def desired_target(cfg: Settings, lane: str) -> tuple[str, str, str]:
    """(platform, chat id, notifier profile) the card should be subscribed to."""
    platform, chat_id = APP, lane
    if cfg.channel != APP and cfg.channel in cfg.targets:
        platform, chat_id = cfg.channel, cfg.targets[cfg.channel]
    return platform, chat_id, os.environ.get(f"SWEEP_NOTIFIER_{platform.upper()}", lane)


def open_cards() -> list[dict[str, Any]]:
    max_age = int(os.environ.get("SWEEP_MAX_AGE_DAYS", "0"))
    since = time.time() - max_age * 86400 if max_age > 0 else 0
    cards = json.loads(hermes(["list", "--json"]) or "[]")
    return [c for c in cards if c.get("id") and c.get("status") not in TERMINAL and (c.get("created_at") or 0) >= since]


def card_lane(card: dict[str, Any], subs: list[dict[str, Any]], cfg: Settings) -> str | None:
    """The originating lane: an app-chat subscription wins, else the router profile that created the card."""
    for sub in subs:
        if sub.get("platform") == APP and sub.get("chat_id"):
            return str(sub["chat_id"])
    creator = card.get("created_by")
    return str(creator) if creator in cfg.routers else None


def sweep_card(card: dict[str, Any], cfg: Settings) -> None:
    task_id = str(card["id"])
    subs = json.loads(hermes(["notify-list", task_id, "--json"]) or "[]")
    lane = card_lane(card, subs, cfg)
    if lane is None:
        return
    platform, chat_id, notifier = desired_target(cfg, lane)
    managed = {(APP, lane), *cfg.targets.items()}
    for sub in subs:
        key = (sub.get("platform"), sub.get("chat_id"))
        if key in managed and key != (platform, chat_id):
            hermes(["notify-unsubscribe", task_id, "--platform", str(key[0]), "--chat-id", str(key[1])], cfg.dry_run)
            log(f"card={task_id} unsubscribe platform={key[0]}")
    if any((s.get("platform"), s.get("chat_id"), s.get("delivery_mode")) == (platform, chat_id, MODE) for s in subs):
        return
    target = ["--platform", platform, "--chat-id", chat_id, "--delivery-mode", MODE, "--notifier-profile", notifier]
    hermes(["notify-subscribe", task_id, *target], cfg.dry_run)
    log(f"card={task_id} subscribe platform={platform} lane={lane} mode={MODE}")


def main(argv: list[str]) -> int:
    cfg = load_settings(argv)
    if cfg.channel != APP and cfg.channel not in cfg.targets:
        log(f"no SWEEP_TARGET_{cfg.channel.upper()} set; using the app", err=True)
    failed = 0
    try:
        cards = open_cards()
    except (subprocess.CalledProcessError, OSError, ValueError) as exc:
        log(f"listing the cards failed: {type(exc).__name__}", err=True)
        return 1
    for card in cards:
        try:
            sweep_card(card, cfg)
        except (subprocess.CalledProcessError, ValueError) as exc:
            failed += 1
            log(f"card={card.get('id')} failed: {type(exc).__name__}", err=True)
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
