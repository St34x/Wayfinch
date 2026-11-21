# SPDX-License-Identifier: Apache-2.0
"""``config check --live`` stats the managed-scope files before ``hermes_cli.config`` is imported (T1.332).

Hermes reads ``<managed>/config.yaml`` while ``hermes_cli.config`` is imported, with a blocking ``read_text``: a guard
that runs after that import no longer prevents the hang. The end-to-end row for it needs the pinned Hermes and a 20 s
timeout; this test is the fast, Hermes-free pin. The real ``glasses.hermes_facts`` runs against the stand-in modules
of ``test_gate_fail_closed`` (all of them already in ``sys.modules``, so the order is read from the ``import``
statements that run, not from ``sys.modules``). Every import of a Hermes module is recorded, with a marker where
``refuse_unsafe_profile_configs`` starts and ends.
"""

from __future__ import annotations

import builtins
import sys

import pytest

from glasses import admin, profile_config_guard

from test_gate_fail_closed import config_check_live, write_home
from test_gate_fail_closed import hermes as stub_hermes  # noqa: F401 - the fixture is used by name

HERMES_TOPS = {"hermes_cli", "hermes_constants", "gateway", "agent", "toolsets", "tools"}
LIGHT = {"hermes_constants", "hermes_cli", "hermes_cli.managed_scope"}  # what the guard may import: no file opened
READS_THE_MANAGED_FILES = "hermes_cli.config"


@pytest.fixture
def import_log(monkeypatch):
    """Every ``import`` of a Hermes module, in order, with ``GUARD-START`` / ``GUARD-END`` around the guard."""
    events: list[str] = []
    real_import = builtins.__import__
    real_guard = profile_config_guard.refuse_unsafe_profile_configs

    def recording_import(name, globals=None, locals=None, fromlist=(), level=0):
        if level == 0 and name.split(".")[0] in HERMES_TOPS:
            events.append(name)
            # ``from pkg import name`` imports ``pkg.name`` only when that is a module (the stand-ins are all loaded)
            events.extend(f"{name}.{item}" for item in fromlist or () if f"{name}.{item}" in sys.modules)
        return real_import(name, globals, locals, fromlist, level)

    def recording_guard():
        events.append("GUARD-START")
        try:
            real_guard()
        finally:
            events.append("GUARD-END")

    monkeypatch.setattr(profile_config_guard, "refuse_unsafe_profile_configs", recording_guard)
    monkeypatch.setattr(builtins, "__import__", recording_import)
    return events


def test_the_guard_runs_before_hermes_cli_config_is_imported(stub_hermes, import_log):  # noqa: F811 - fixture by name
    code, out = config_check_live(write_home(stub_hermes.home))
    assert code == admin.EXIT_OK, out
    assert import_log.count("GUARD-START") == import_log.count("GUARD-END") == 1
    before = import_log[: import_log.index("GUARD-END")]
    assert set(before) - {"GUARD-START"} <= LIGHT, f"a heavy module was imported before the guard ended: {before}"
    assert READS_THE_MANAGED_FILES in import_log[import_log.index("GUARD-END") :], "the run never imported the module"


def test_a_refusal_by_the_guard_imports_no_other_hermes_module(stub_hermes, import_log, monkeypatch):  # noqa: F811 - fixture by name
    managed = stub_hermes.home / "managed"
    (managed / "config.yaml").mkdir(parents=True)  # a directory: refused by kind, never read
    monkeypatch.setattr(sys.modules["hermes_cli.managed_scope"], "get_managed_dir", lambda: managed)
    code, out = config_check_live(write_home(stub_hermes.home))
    assert code == admin.EXIT_ERRORS, out
    assert f"error: hermes: {managed / 'config.yaml'}: not a regular file (directory)" in out
    assert set(import_log) - {"GUARD-START", "GUARD-END"} <= LIGHT, import_log
