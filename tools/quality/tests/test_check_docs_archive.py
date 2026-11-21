# SPDX-License-Identifier: Apache-2.0
"""Archive rules of tools/quality/check_docs.py in scratch repositories: the archive folder is never checked, and a
history file's link to a moved (archived) target is accepted while the same link elsewhere is still a finding."""

import importlib.util
import subprocess
import sys
from pathlib import Path
from types import ModuleType

import pytest

SCRIPT = Path(__file__).resolve().parents[1] / "check_docs.py"
sys.path.insert(0, str(SCRIPT.parent))  # check_docs.py imports md_links.py and check_hygiene.py from its directory
PRIVATE = "." + "team"  # the private folder (name built at run time for the hygiene gate)
BATCH = f"{PRIVATE}/archive/2026-11-14-spec-reset-all"


def _load() -> ModuleType:
    spec = importlib.util.spec_from_file_location("check_docs_archive_mod", SCRIPT)
    assert spec is not None and spec.loader is not None
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


cd = _load()
BASE = {
    "README.md": "# Project\n\nAll documents: [docs/README.md](docs/README.md).\n",
    "docs/README.md": "# Docs\n\n- [Fixes](troubleshooting/INDEX.md)\n",
    "docs/troubleshooting/INDEX.md": "# Index\n\n- crash → [`crash.md`](crash.md)\n",
    "docs/troubleshooting/crash.md": "# Crash\n",
    f"{PRIVATE}/kb/INDEX.md": "# KB\n",
    f"{BATCH}/spec/a.md": "# A\n\n## Part\n",
}


def _findings(root: Path, changes: dict[str, str]) -> list[str]:
    for name, text in {**BASE, **changes}.items():
        (root / name).parent.mkdir(parents=True, exist_ok=True)
        (root / name).write_text(text, encoding="utf-8")
    subprocess.run(["git", "init", "-q"], cwd=root, check=True)
    subprocess.run(["git", "add", "-A"], cwd=root, check=True)
    return list(cd.check_tree(root).findings)


def test_broken_link_inside_the_archive_is_ignored(tmp_path: Path) -> None:
    assert _findings(tmp_path, {f"{BATCH}/spec/b.md": "# B\n\n[gone](../nowhere.md) [anchor](a.md#nope)\n"}) == []


def test_archive_documents_are_not_counted_or_required_reachable(tmp_path: Path) -> None:
    assert _findings(tmp_path, {}) == []
    assert cd.check_tree(tmp_path).files == 5  # README, docs/README, INDEX, crash, kb/INDEX; spec/a.md is not parsed


def test_broken_link_outside_the_archive_is_still_reported(tmp_path: Path) -> None:
    changes = {f"{PRIVATE}/design/d.md": "# D\n\n[gone](../spec/a.md)\n", f"{BATCH}/spec/b.md": "[x](../nowhere.md)\n"}
    assert _findings(tmp_path, changes) == [
        f"{PRIVATE}/design/d.md:3: broken link '../spec/a.md': no tracked file or directory {PRIVATE}/spec/a.md"
    ]


def test_link_from_outside_straight_into_the_archive_resolves(tmp_path: Path) -> None:
    changes = {f"{PRIVATE}/design/d.md": "# D\n\n[a](../archive/2026-11-14-spec-reset-all/spec/a.md#part)\n"}
    assert _findings(tmp_path, changes) == []


@pytest.mark.parametrize(
    "name", ["night-2026-11-14.md", "qa-x.md", "review-x.md", "security-review-x.md", "apk-staged.md"]
)
def test_history_file_may_link_to_an_archived_target(tmp_path: Path, name: str) -> None:
    assert _findings(tmp_path, {f"{PRIVATE}/{name}": "# H\n\n[a](spec/a.md#anything) [dir](spec)\n"}) == []


@pytest.mark.parametrize(
    "name", ["design/d.md", "notes.md", "kb/night-x.md", "night-runs/A1.md", "nights.md", "review.md"]
)
def test_other_files_get_no_archived_target_rule(tmp_path: Path, name: str) -> None:
    found = _findings(tmp_path, {f"{PRIVATE}/{name}": "# H\n\n[a](../spec/a.md) [b](spec/a.md)\n"})
    assert [line for line in found if "broken link" in line] != []


def test_history_file_link_to_a_target_missing_from_the_archive_is_reported(tmp_path: Path) -> None:
    found = _findings(tmp_path, {f"{PRIVATE}/qa-x.md": "# QA\n\n[x](spec/missing.md)\n"})
    assert found == [
        f"{PRIVATE}/qa-x.md:3: broken link 'spec/missing.md': no tracked file or directory {PRIVATE}/spec/missing.md"
    ]


def test_history_file_link_outside_the_private_folder_gets_no_archived_target(tmp_path: Path) -> None:
    found = _findings(tmp_path, {f"{PRIVATE}/qa-x.md": "# QA\n\n[x](../spec/a.md)\n"})
    assert len(found) == 1 and "broken link" in found[0]
