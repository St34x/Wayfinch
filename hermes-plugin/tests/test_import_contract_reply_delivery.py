# SPDX-License-Identifier: Apache-2.0
"""The import contract of ``.importlinter`` (``make check-imports`` runs ``lint-imports`` on it): the reply-delivery
adapter is one of the modules the pure core may never import, directly or through another module."""

from __future__ import annotations

import configparser

from conftest import PLUGIN_ROOT

_CONTRACT = "importlinter:contract:core-purity"


def _listed(key: str) -> set[str]:
    parser = configparser.ConfigParser()
    parser.read(PLUGIN_ROOT.parent / ".importlinter")
    lines = (line.strip() for line in parser[_CONTRACT][key].splitlines())
    return {line for line in lines if line and not line.startswith("#")}


def test_reply_delivery_is_forbidden_to_the_core_and_is_no_core_module():
    assert "glasses.reply_delivery" in _listed("forbidden_modules")
    assert "glasses.reply_delivery" not in _listed("source_modules")
    assert (PLUGIN_ROOT / "glasses" / "reply_delivery.py").is_file()  # a listed name that exists
