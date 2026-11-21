# SPDX-License-Identifier: Apache-2.0
"""The Hermes readers of ``config check --live`` live in ``glasses.hermes_read`` and ``glasses.hermes_facts`` keeps its
facts and the names it imports from there (T1.335, a split that moves code only).

Pinned here, none of it needs a Hermes install: where each moved name is defined and that ``hermes_facts`` and ``admin``
hand out the very same objects; that the names which stay are still defined in ``hermes_facts``; that the T1.45 contract
list in the ``hermes_facts`` docstring names each function in the module it lives in; that the new module imports no
Hermes package at import time and nothing from ``hermes_facts`` (no cycle); the import-linter contract; and the
patch rule the module docstring states (a patch on a name must target the module that calls it).
"""

from __future__ import annotations

import ast
import configparser
import re
import subprocess
import sys
from pathlib import Path

import pytest

from glasses import admin, hermes_env, hermes_facts, hermes_read

from conftest import PLUGIN_DIR, PLUGIN_ROOT

IMPORTLINTER = PLUGIN_ROOT.parent / ".importlinter"
MOVED = (
    "HermesContractError",
    "allow_all_bridged",
    "known_toolsets",
    "merged_profile_config",
    "quarantined_import",
    "read_allow_all_bridge",
    "read_gateway_config",
    "read_profile_config",
    "section",
    "unsafe_env_problems",
)
STAYING = (
    "HermesFacts",
    "ProfileFacts",
    "approvals_timeout",
    "gateway_enabled",
    "hermes_facts",
    "lanes_to_route",
    "profile_facts",
    "stt_language",
)
HERMES_TOP_LEVEL = ("hermes_cli", "hermes_constants", "gateway", "agent", "tools", "toolsets")


@pytest.mark.parametrize("name", MOVED)
def test_a_moved_name_is_defined_in_hermes_read_and_hermes_facts_hands_out_the_same_object(name):
    moved = getattr(hermes_read, name)
    assert getattr(hermes_facts, name) is moved
    assert moved.__module__ == "glasses.hermes_read"


def test_the_bridge_flag_name_moved_with_its_only_user_and_is_not_handed_out_by_hermes_facts():
    assert hermes_read.BRIDGED_FLAG == "_BRIDGED_ALLOW_ALL_USERS"  # gateway.config_loader's private flag at the pin
    assert not hasattr(hermes_facts, "BRIDGED_FLAG")  # no importer ever read it from there


def test_admin_hands_out_the_one_contract_error_class():
    assert admin.HermesContractError is hermes_read.HermesContractError
    assert issubclass(hermes_read.HermesContractError, RuntimeError)


@pytest.mark.parametrize("name", STAYING)
def test_a_name_that_stays_is_defined_in_hermes_facts_and_not_in_hermes_read(name):
    assert getattr(hermes_facts, name).__module__ == "glasses.hermes_facts"
    assert not hasattr(hermes_read, name)


def test_hermes_read_defines_exactly_the_moved_names():
    own = {
        name
        for name, obj in vars(hermes_read).items()
        if not name.startswith("_") and getattr(obj, "__module__", "glasses.hermes_read") == "glasses.hermes_read"
    }
    own -= {"annotations"}  # ``from __future__ import annotations``
    public_defs = {n for n in own if n in MOVED}
    assert public_defs == set(MOVED)
    assert not [n for n in own if n not in MOVED and callable(getattr(hermes_read, n))], "an unlisted public callable"


def test_the_t145_list_names_each_function_in_the_module_it_lives_in():
    listed = re.findall(r"``(hermes_facts|hermes_read|hermes_env)\.([A-Za-z_]\w*)``", hermes_facts.__doc__ or "")
    assert listed
    modules = {"hermes_facts": hermes_facts, "hermes_read": hermes_read, "hermes_env": hermes_env}
    for module_name, name in listed:
        target = getattr(modules[module_name], name, None)
        assert target is not None, f"{module_name}.{name} is in the T1.45 list but does not exist"
        if module_name != "hermes_env":
            assert target.__module__ == f"glasses.{module_name}", f"{name} is listed under the wrong module"
    for name in ("read_profile_config", "read_gateway_config", "read_allow_all_bridge", "known_toolsets"):
        assert ("hermes_read", name) in listed
    assert ("hermes_read", "quarantined_import") in listed
    assert ("hermes_facts", "stt_language") in listed


def _imports(path: Path) -> set[str]:
    tree = ast.parse(path.read_text(encoding="utf-8"))
    found: set[str] = set()
    for node in tree.body:  # module level only: the Hermes imports sit inside function bodies
        if isinstance(node, ast.Import):
            found |= {alias.name for alias in node.names}
        elif isinstance(node, ast.ImportFrom):
            found.add(("." * node.level) + (node.module or ""))
            found |= {("." * node.level) + (node.module or "") + "." + alias.name for alias in node.names}
    return found


def test_hermes_read_imports_nothing_from_hermes_facts_and_no_hermes_package_at_module_level():
    found = _imports(PLUGIN_DIR / "hermes_read.py")
    assert not [i for i in found if i.lstrip(".").split(".")[0] == "hermes_facts" or "hermes_facts" in i.split(".")]
    top = {i.split(".")[0] for i in found if not i.startswith(".")}
    assert not top & set(HERMES_TOP_LEVEL)


def test_importing_the_readers_loads_no_hermes_module_and_hermes_read_loads_without_hermes_facts():
    code = (
        "import sys\n"
        f"sys.path.insert(0, {str(PLUGIN_ROOT)!r})\n"
        "import glasses.hermes_read\n"
        "assert 'glasses.hermes_facts' not in sys.modules, 'hermes_read pulled in hermes_facts'\n"
        "import glasses.hermes_facts\n"
        f"bad = [m for m in {HERMES_TOP_LEVEL!r} if m in sys.modules]\n"
        "assert not bad, bad\n"
    )
    result = subprocess.run(
        [sys.executable, "-c", code], capture_output=True, text=True, timeout=60, check=False, cwd=PLUGIN_ROOT.parent
    )
    assert result.returncode == 0, result.stderr[-600:]


def test_the_import_linter_contract_names_both_modules_and_the_pure_core_neither():
    parser = configparser.ConfigParser()
    parser.read(IMPORTLINTER, encoding="utf-8")
    contract = parser["importlinter:contract:core-purity"]
    forbidden = contract["forbidden_modules"].split()
    core = contract["source_modules"].split()
    for module in ("glasses.hermes_facts", "glasses.hermes_read"):
        assert module in forbidden
        assert module not in core


def test_the_section_helper_accepts_a_mapping_or_nothing_and_names_the_shape_it_refuses():
    assert hermes_read.section({"a": {"b": 1}}, "a") == {"b": 1}
    assert hermes_read.section({"a": None}, "a") == {}
    assert hermes_read.section({}, "a") == {}
    with pytest.raises(hermes_read.HermesContractError, match="section 'a' is a list, not a mapping"):
        hermes_read.section({"a": []}, "a")
    with pytest.raises(hermes_read.HermesContractError, match="config is a list, not a mapping"):
        hermes_read.section([], "a")


def test_a_patch_on_hermes_facts_reaches_its_own_callers_and_a_patch_on_hermes_read_does_not(monkeypatch):
    config = {"approvals": {"timeout": 9}}
    assert hermes_facts.approvals_timeout(config) == 9
    monkeypatch.setattr(hermes_read, "section", lambda _config, _key: {"timeout": 1})
    assert hermes_facts.approvals_timeout(config) == 9, "hermes_facts keeps its own binding of the moved name"
    monkeypatch.setattr(hermes_facts, "section", lambda _config, _key: {"timeout": 1})
    assert hermes_facts.approvals_timeout(config) == 1
