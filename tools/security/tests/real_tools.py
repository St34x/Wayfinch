# SPDX-License-Identifier: Apache-2.0
"""One gate for the tests that run a real pinned binary: osv-scanner with the fetched database (SCA_TOOLS, T1.208d) or
opengrep (SAST_TOOLS, T1.208e). A host without what a test needs (a fresh ARM runner has no `.local/tools`) skips it
with a reason naming the missing paths and `make security-fetch`; with SCA_REAL_REQUIRED=1 (the server and release
gates; one variable for both kinds of test) the same absence is a failure, so a required run can never pass by skipping.
`make security-sca` and `make security-sast` are not affected: they stay fail-closed (exit 2). A SAST test that runs the
real binary says so with `@pytest.mark.usefixtures("real_opengrep")` (the fixture below)."""

import os
from collections.abc import Mapping
from pathlib import Path

import common
import pytest

REQUIRED_ENV = "SCA_REAL_REQUIRED"
PROVISION = "run `make security-fetch` (the only network step; tools/security/README.md)"
DB = "osv-db"
SCA_TOOLS = ("osv-scanner", DB)  # the binary and the database manifest
SAST_TOOLS = ("opengrep",)


@pytest.fixture
def real_opengrep() -> None:
    """Gate for a SAST test that runs the real opengrep binary: skip, or fail under SCA_REAL_REQUIRED=1, without it.
    A test module binds it with `real_opengrep = real_tools.real_opengrep` (a `conftest.py` would clash with
    tools/codegen/tests/conftest.py under mypy)."""
    require(SAST_TOOLS)


def _path(tools: Path, name: str, key: str) -> Path:
    if name == DB:
        return tools / DB / "manifest.txt"
    pin = common.read_pins(common.PINS_FILE).get((name, key))
    return tools / pin.tool / pin.version / pin.asset if pin else tools / name / f"<no pin for {key}>"


def missing(tools: Path, key: str, needs: tuple[str, ...] = SCA_TOOLS) -> list[Path]:
    """The files of `needs` (pinned binaries of platform `key`, the database manifest) that are not files in `tools`."""
    return [path for path in (_path(tools, name, key) for name in needs) if not path.is_file()]


def require(needs: tuple[str, ...] = SCA_TOOLS) -> None:
    """The gate for this machine: SECURITY_TOOLS_DIR or .local/tools, the process environment, the platform."""
    gate(common.tools_dir(common.REPO), os.environ, common.platform_key(), needs)


def gate(tools: Path, env: Mapping[str, str], key: str, needs: tuple[str, ...] = SCA_TOOLS) -> None:
    """Return when the real tools are present; else fail (SCA_REAL_REQUIRED=1) or skip, naming what is missing."""
    absent = missing(tools, key, needs)
    if not absent:
        return
    names = ", ".join(str(path) for path in absent)
    what = "opengrep binary" if needs == SAST_TOOLS else "osv-scanner binary or OSV database"
    if env.get(REQUIRED_ENV) == "1":
        pytest.fail(f"{REQUIRED_ENV}=1 but the real {what} is absent: {names}; {PROVISION}", pytrace=False)
    pytest.skip(f"the real {what} is absent: {names}; {PROVISION}; {REQUIRED_ENV}=1 turns this skip into a failure")
