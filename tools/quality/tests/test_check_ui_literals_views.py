# SPDX-License-Identifier: Apache-2.0
"""The View rules of the no-literal gate as a program: scope, allowed paths, baseline blocks of the real tree."""

import re
from pathlib import Path

import _gate_path
import check_ui_literals as gate
import pytest
from check_size import ConfigError
from ui_literal_rules import VIEW_RULES
from ui_literals_cases import APP_DEBUG, APP_MAIN, KT, SHELL_PKG

from test_check_ui_literals_tree import HEAD, make_repo, run

REPO = _gate_path.QUALITY.parents[1]
BASELINE = REPO / "tools/quality/ui-literals-baseline.txt"
README = REPO / "tools/quality/README.md"
VIEW_SOURCE = "val p = style.px(16)\n"
# components.md 7.1: the NR-8 = C screens (operator decision 2026-11-15), by path.
NR8_EXPECTED = (
    "android/app/src/main/kotlin/app/hudcompanion/enroll/EnrollActivity.kt",
    "android/app/src/main/kotlin/app/hudcompanion/ui/StorageErrorActivity.kt",
    "android/app/src/debug/kotlin/app/hudcompanion/debug/LinkSettingsActivity.kt",
    "android/app/src/debug/kotlin/app/hudcompanion/debug/AboutActivity.kt",
    "android/app/src/debug/kotlin/app/hudcompanion/debug/proto/PrototypeActivity.kt",
    "android/app/src/debug/kotlin/app/hudcompanion/debug/proto/TryAgainBanner.kt",
    "android/app/src/debug/kotlin/app/hudcompanion/debug/proto/ReEnrolDialog.kt",
)
TASK_BLOCKS = {f"DS-{number:02d}" for number in range(7, 27)} - {"DS-20", "DS-21"}


def test_the_nr8_screen_list_is_the_one_of_the_design() -> None:
    assert set(gate.NR8_SCREENS) == set(NR8_EXPECTED)
    assert set(gate.NR8_DEBUG_SCREENS) == {path for path in NR8_EXPECTED if "/src/debug/" in path}


def test_src_debug_of_the_app_is_scanned(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    path = APP_DEBUG + "Screen.kt"
    code, _, err = run(make_repo(tmp_path, {KT: "val a = 1\n", path: VIEW_SOURCE}), capsys)
    assert code == 1 and f"{path}:1: view-literal" in err


@pytest.mark.parametrize("path", [p for p in NR8_EXPECTED if "/src/debug/" in p])
def test_the_nr8_debug_screens_are_not_scanned(path: str, tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    source = VIEW_SOURCE + "val c = Color.Red\nval b = Button(context)\n"
    assert run(make_repo(tmp_path, {KT: "val a = 1\n", path: source}), capsys)[0] == 0


@pytest.mark.parametrize(
    "path",
    [
        "android/app/src/debug/test/kotlin/app/hudcompanion/debug/proto/ProtoRig.kt",
        "android/app/src/debug/i18n-pending/Strings.kt",
        "android/ui-tokens/themes/daylight.kt",
        "android/app/src/release/kotlin/app/x/Screen.kt",
    ],
)
def test_other_source_sets_and_theme_data_are_not_scanned(
    path: str, tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    assert run(make_repo(tmp_path, {KT: "val a = 1\n", path: VIEW_SOURCE}), capsys)[0] == 0


def test_debug_resource_xml_is_scanned(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    path = "android/app/src/debug/res/values/d.xml"
    root = make_repo(tmp_path, {KT: "val a = 1\n", path: '<resources><dimen name="x">12dp</dimen></resources>\n'})
    code, _, err = run(root, capsys)
    assert code == 1 and f"{path}:1: xml-dimen" in err


@pytest.mark.parametrize(
    ("path", "rule"),
    [
        (SHELL_PKG + "Screen.kt", "kit-boundary"),
        (APP_MAIN + "ui/pages/AssistantViews.kt", "kit-boundary"),
        (APP_MAIN + "ui/home/QuickListTile.kt", "kit-boundary"),
    ],
)
def test_a_platform_widget_outside_the_kit_fails_the_program(
    path: str, rule: str, tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    root = make_repo(tmp_path, {KT.replace("Screen", "Other"): "val a = 1\n", path: "val v = ImageView(context)\n"})
    code, _, err = run(root, capsys)
    assert code == 1 and f"{path}:1: {rule}" in err


def test_the_nr8_screens_of_the_main_source_set_still_get_the_other_rules(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    path = APP_MAIN + "enroll/EnrollActivity.kt"
    source = "val b = Button(context)\n" + VIEW_SOURCE
    code, _, err = run(make_repo(tmp_path, {KT: "val a = 1\n", path: source}), capsys)
    assert code == 1 and f"{path}:2: view-literal" in err and "kit-boundary" not in err


def test_a_view_finding_can_be_baselined_by_a_design_system_task(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    baseline = f"{HEAD}\n# DS-24 every value through KitStyle\n{KT}::view-literal:1 # DS-24\n"
    assert run(make_repo(tmp_path / "ok", {KT: VIEW_SOURCE}, baseline), capsys)[0] == 0
    grown = run(make_repo(tmp_path / "grown", {KT: VIEW_SOURCE + VIEW_SOURCE}, baseline), capsys)
    assert grown[0] == 1 and "2 findings, baseline allows 1 (grew)" in grown[2]
    stale = run(make_repo(tmp_path / "stale", {KT: "val a = 1\n"}, baseline), capsys)
    assert stale[0] == 1 and "stale baseline entry" in stale[2]


@pytest.mark.parametrize(
    "path",
    ["android/glasses/src/main/kotlin/app/x/Link.kt", "android/app/src/main/kotlin/app/hudcompanion/service/A.kt"],
)
def test_files_outside_the_phone_ui_get_no_view_rule(path: str) -> None:
    assert gate.rules_for(path) == frozenset()
    assert gate.rules_for(path, "import android.view.View\n") == frozenset(VIEW_RULES)


def test_rules_for_takes_away_only_what_the_path_is_allowed() -> None:
    every = frozenset(VIEW_RULES)
    assert gate.rules_for(KT) == every
    assert gate.rules_for(SHELL_PKG + "kit/Card.kt") == every - {"kit-boundary"}
    assert gate.rules_for(SHELL_PKG + "kit/KitStyle.kt") == every - {"kit-boundary", "theme-bypass"}
    assert gate.rules_for(gate.THEME_READERS[1]) == every - {"theme-bypass"}
    for mirror in gate.MIRROR_FILES:
        assert gate.rules_for(mirror) == every - {"kit-boundary"}
    assert gate.rules_for(NR8_EXPECTED[0]) == every - {"kit-boundary"}


def test_the_baseline_parser_takes_task_design_system_and_decision_blocks() -> None:
    text = (
        f"{HEAD}\n# T1.5 x\na::b:1 # T1.5\n\n# DS-07 shape\nc::d:2 # DS-07\n\n"
        "# NR-8 C: kept by operator decision\ne::f:3 # NR-8\n"
    )
    assert {key: (e.limit, e.task) for key, e in gate.parse_baseline(text).items()} == {
        "a::b": (1, "T1.5"),
        "c::d": (2, "DS-07"),
        "e::f": (3, "NR-8"),
    }


@pytest.mark.parametrize(
    "text",
    [
        "# DS-07 x\nc::d:2 # DS-08\n",
        "c::d:2 # DS-07\n",
        "# DS-07 x\nc::d:2 # DS-07\nc::d:3 # DS-07\n",
        "# DS-07 x\nc::d:2 # FOO-1\n",
        "# DS-07 x\nc::d two # DS-07\n",
    ],
)
def test_a_bad_baseline_is_refused(text: str) -> None:
    with pytest.raises(ConfigError):
        gate.parse_baseline(text)


def test_every_baseline_entry_of_the_real_tree_sits_in_the_block_of_the_task_that_removes_it() -> None:
    entries = gate.parse_baseline(BASELINE.read_text(encoding="utf-8"))
    assert entries, "the post-merge tree has findings; an empty baseline means the new rules found nothing"
    allowed = TASK_BLOCKS | {"NR-8"}
    for key, entry in entries.items():
        assert entry.task in allowed or re.fullmatch(r"T\d+\.\d+[a-z]?", entry.task), key
        rule = key.rsplit("::", 1)[-1]
        if rule == "theme-bypass":
            assert entry.task in {"DS-24", "DS-23", "NR-8"}, key
    dscopy = {k.split("::")[0].rsplit("/", 1)[-1] for k, e in entries.items() if e.task == "DS-23"}
    assert dscopy == {"KitColours.kt", "KitGeometry.kt"}
    assert not {"DS-20", "DS-21"} & {e.task for e in entries.values()}


def test_the_nr8_block_is_marked_as_the_operator_decision_and_holds_no_other_task() -> None:
    text = BASELINE.read_text(encoding="utf-8")
    assert re.search(r"^# NR-8 C: kept by operator decision 2026-11-15", text, re.MULTILINE)
    entries = gate.parse_baseline(text)
    assert {k.split("::")[0] for k, e in entries.items() if e.task == "NR-8"} <= set(gate.NR8_SCREENS)


def test_the_readme_not_caught_list_matches_the_new_rules() -> None:
    text = README.read_text(encoding="utf-8")
    assert all(rule in text for rule in VIEW_RULES)
    not_caught = text.split("Not caught yet", 1)[1].split("## Invariants", 1)[0]
    assert "Typeface.create(..)" not in not_caught and "`src/debug` or flavour" not in not_caught
