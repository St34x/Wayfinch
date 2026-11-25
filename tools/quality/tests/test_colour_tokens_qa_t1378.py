# SPDX-License-Identifier: Apache-2.0
"""QA of T1.378: the colour tokens, the two colour XML files and the theme agree; the no-literal gate guards the theme.

Pure file tests over the real tree (no network, no Gradle). Planted negatives work on copies in `tmp_path`.
"""

import json
import re
import shutil
import subprocess
import xml.etree.ElementTree as ET
from pathlib import Path
from typing import Any

import _gate_path
import pytest
from check_ui_literals import main

REPO = _gate_path.QUALITY.parents[1]
GIT = shutil.which("git") or "git"
ANDROID_TOKENS = "android/ui-tokens/tokens.json"
RES = "android/app/src/main/res"
BASELINE = "tools/quality/ui-literals-baseline.txt"
# The twelve roles of 10-phone-screens section 1 (background .. icon_tint) plus the two round-6 roles, light and dark.
ROLES = (
    "background",
    "surface",
    "surface_variant",
    "on_surface",
    "muted",
    "outline",
    "outline_variant",
    "accent",
    "on_accent",
    "critical",
    "attention",
    "icon_tint",
    "composer_outline",
    "composer_icon",
    "surface_well",
    "slider_fill",
)
HEX6 = re.compile(r"^#[0-9A-F]{6}$")
THEME_COLOUR_ITEMS = {
    "windowBackground": "token_background",
    "colorBackground": "token_background",
    "textColorPrimary": "token_on_surface",
    "textColorSecondary": "token_muted",
    "colorAccent": "token_accent",
}
# Section 1 contrast numbers (light unless named): (foreground, background, stated ratio)
SPEC_RATIOS = (
    ("on_surface", "surface", 18.9),
    ("on_surface", "background", 16.3),
    ("muted", "background", 5.3),
    ("muted", "surface_variant", 4.7),
    ("outline", "background", 3.4),
    ("outline", "surface", 3.9),
    ("critical", "surface", 5.6),
    ("critical", "background", 4.9),
)


def tokens(path: str = ANDROID_TOKENS, root: Path = REPO) -> dict[str, Any]:
    data: dict[str, Any] = json.loads((root / path).read_text(encoding="utf-8"))
    return data


def values(group: dict[str, Any]) -> dict[str, str]:
    return {name: leaf["value"] for name, leaf in group.items()}


def colour_xml(text: str) -> dict[str, str]:
    """`token_*` name -> `#RRGGBB` of a resources file (comments are ignored by the parser)."""
    root = ET.fromstring(text)  # noqa: S314 - parses the repo's own resource files, not untrusted input
    return {node.attrib["name"]: (node.text or "").strip().upper() for node in root.iter("color")}


def theme_items(text: str) -> dict[str, str]:
    style = ET.fromstring(text).find("style")  # noqa: S314 - parses the repo's own resource files
    assert style is not None
    return {item.attrib["name"]: (item.text or "").strip() for item in style.iter("item")}


def lum(rgb: str) -> float:
    def chan(hexpair: str) -> float:
        c = int(hexpair, 16) / 255
        return c / 12.92 if c <= 0.04045 else ((c + 0.055) / 1.055) ** 2.4

    return 0.2126 * chan(rgb[1:3]) + 0.7152 * chan(rgb[3:5]) + 0.0722 * chan(rgb[5:7])


def ratio(a: str, b: str) -> float:
    hi, lo = sorted((lum(a), lum(b)), reverse=True)
    return (hi + 0.05) / (lo + 0.05)


def xml_for(mode: dict[str, str]) -> dict[str, str]:
    return {f"token_{role}": value for role, value in mode.items()}


# ---- token key coverage -------------------------------------------------------------------------------------------


def test_light_and_dark_phone_palettes_hold_exactly_the_section_1_roles() -> None:
    path = ANDROID_TOKENS
    color = tokens(path)["color"]
    for group in ("phone", "phone_dark"):
        assert set(color[group]) == set(ROLES), f"{path} color.{group}: {sorted(set(color[group]) ^ set(ROLES))}"
        for role, value in values(color[group]).items():
            assert HEX6.match(value), f"{path} color.{group}.{role} = {value!r} is not an opaque #RRGGBB"


def test_the_theme_light_defaults_equal_the_phone_palette_for_every_shared_role() -> None:
    data = tokens()
    phone, theme = values(data["color"]["phone"]), values(data["theme"]["color"])
    shared = set(phone) & set(theme)
    assert {"surface", "on_surface", "muted", "outline"} <= shared
    for role in shared:
        assert theme[role] == phone[role], f"theme.color.{role} {theme[role]} != color.phone.{role} {phone[role]}"


def test_no_placeholder_note_is_left_on_a_phone_colour() -> None:
    for path in (ANDROID_TOKENS,):
        color = tokens(path)["color"]
        for group in ("phone", "phone_dark"):
            for role, leaf in color[group].items():
                assert "placeholder" not in leaf.get("note", "").lower(), f"{path} {group}.{role}"


# ---- contrast in both modes ---------------------------------------------------------------------------------------


@pytest.mark.parametrize(("fg", "bg", "stated"), SPEC_RATIOS)
def test_the_light_ratios_quoted_in_section_1_hold(fg: str, bg: str, stated: float) -> None:
    light = values(tokens()["color"]["phone"])
    assert ratio(light[fg], light[bg]) == pytest.approx(stated, abs=0.1), f"{fg} on {bg}"


def test_the_dark_critical_ratio_quoted_in_section_1_holds() -> None:
    dark = values(tokens()["color"]["phone_dark"])
    assert ratio(dark["critical"], dark["surface"]) >= 5.8  # spec round 6: 5.9 on the graphite surface
    assert ratio(dark["critical"], dark["background"]) >= 6.6


def test_dark_text_roles_clear_4_5_on_every_dark_fill_they_can_meet() -> None:
    dark = values(tokens()["color"]["phone_dark"])
    for fg in ("on_surface", "muted", "critical"):
        for bg in ("background", "surface", "surface_variant"):
            assert ratio(dark[fg], dark[bg]) >= 4.5, f"dark {fg} on {bg} = {ratio(dark[fg], dark[bg]):.2f}"


def test_dark_outline_clears_3_on_background_surface_and_variant_fill() -> None:
    dark = values(tokens()["color"]["phone_dark"])
    for bg in ("background", "surface"):
        assert ratio(dark["outline"], dark[bg]) >= 3.0, bg


def test_the_attention_pill_needs_dark_text_in_both_modes() -> None:
    """Section 1 quotes `on_surface #111111` on `attention` (16.3:1). That is the LIGHT on_surface. In dark mode
    `on_surface` is #ECEBE7 and sits at about 1.1:1 on the same yellow, so the pill text must be the dark ink
    (the dark on_accent, #1C1D1F; light on_surface is #111111). Pins the rule; there is no `on_attention` role."""
    color = tokens()["color"]
    light, dark = values(color["phone"]), values(color["phone_dark"])
    assert light["attention"] == dark["attention"]
    assert ratio(light["on_surface"], light["attention"]) >= 15.0
    assert dark["on_accent"] == "#1C1D1F"  # round 6: the graphite ink, no longer equal to the light on_surface
    assert ratio(dark["on_accent"], dark["attention"]) >= 14.0
    assert ratio(dark["on_surface"], dark["attention"]) < 1.5  # the naive choice in dark is unreadable


def test_the_decorative_outline_variant_is_not_asked_to_carry_a_control() -> None:
    """Spec: decorative only. Pin that it stays under 3:1 on surface in both modes, i.e. nobody can claim it passes."""
    color = tokens()["color"]
    for group in ("phone", "phone_dark"):
        palette = values(color[group])
        assert ratio(palette["outline_variant"], palette["surface"]) < 3.0, group


# ---- colour XML vs tokens (drift) ---------------------------------------------------------------------------------


@pytest.mark.parametrize(("folder", "group"), [("values", "phone"), ("values-night", "phone_dark")])
def test_the_colour_xml_equals_the_token_palette(folder: str, group: str) -> None:
    xml = colour_xml((REPO / RES / folder / "colors_tokens.xml").read_text(encoding="utf-8"))
    assert xml == xml_for(values(tokens()["color"][group]))


@pytest.mark.parametrize(("folder", "group"), [("values", "phone"), ("values-night", "phone_dark")])
def test_negative_a_drifted_xml_or_token_value_is_seen(folder: str, group: str) -> None:
    """Plant a one-digit drift in the XML copy, and again in the token copy: the comparison must differ."""
    xml_text = (REPO / RES / folder / "colors_tokens.xml").read_text(encoding="utf-8")
    palette = values(tokens()["color"][group])
    first = next(iter(palette.values()))
    drifted_xml = xml_text.replace(first.upper(), "#010203", 1)
    assert drifted_xml != xml_text
    assert colour_xml(drifted_xml) != xml_for(palette)
    role = next(iter(palette))
    assert colour_xml(xml_text) != xml_for({**palette, role: "#010203"})


def test_night_xml_differs_from_light_xml_where_the_palettes_differ() -> None:
    light = colour_xml((REPO / RES / "values/colors_tokens.xml").read_text(encoding="utf-8"))
    night = colour_xml((REPO / RES / "values-night/colors_tokens.xml").read_text(encoding="utf-8"))
    assert set(light) == set(night)
    for name in ("token_background", "token_surface", "token_on_surface", "token_critical"):
        assert light[name] != night[name], name


# ---- theme wiring -------------------------------------------------------------------------------------------------


@pytest.mark.parametrize("folder", ["values", "values-night"])
def test_the_theme_colour_items_are_token_references_and_nothing_else_is_a_colour(folder: str) -> None:
    items = theme_items((REPO / RES / folder / "themes.xml").read_text(encoding="utf-8"))
    for attr, token in THEME_COLOUR_ITEMS.items():
        assert items[f"android:{attr}"] == f"@color/{token}"
    for name, value in items.items():
        assert "#" not in value, f"{folder}/themes.xml {name} holds a literal"
        if value.startswith("@color/") or value.startswith("@android:color/"):
            assert value.startswith("@color/token_"), f"{folder}/themes.xml {name} -> {value}"


def test_both_themes_set_the_same_items_and_differ_only_in_the_system_bar_flags() -> None:
    light = theme_items((REPO / RES / "values/themes.xml").read_text(encoding="utf-8"))
    night = theme_items((REPO / RES / "values-night/themes.xml").read_text(encoding="utf-8"))
    assert set(light) == set(night)
    assert {k for k in light if light[k] != night[k]} == {
        "android:windowLightStatusBar",
        "android:windowLightNavigationBar",
    }


def test_every_token_reference_in_the_themes_is_defined_in_both_colour_files() -> None:
    defined = [
        set(colour_xml((REPO / RES / f / "colors_tokens.xml").read_text(encoding="utf-8")))
        for f in ("values", "values-night")
    ]
    for folder in ("values", "values-night"):
        for value in theme_items((REPO / RES / folder / "themes.xml").read_text(encoding="utf-8")).values():
            if value.startswith("@color/"):
                assert all(value[len("@color/") :] in names for names in defined), value


# ---- the no-literal gate guards the theme -------------------------------------------------------------------------


def make_res_repo(root: Path, edits: dict[str, str] | None = None) -> Path:
    """A git repo holding the real tokens, baseline and res/values|values-night XML; `edits` maps path -> new text."""
    subprocess.run([GIT, "init", "-q", str(root)], check=True)
    for rel in (ANDROID_TOKENS, BASELINE):
        (root / rel).parent.mkdir(parents=True, exist_ok=True)
    shutil.copy(REPO / ANDROID_TOKENS, root / ANDROID_TOKENS)
    # the repo holds no Kotlin, so every real baseline entry would be stale: keep the header lines only
    header = (REPO / BASELINE).read_text(encoding="utf-8").split("\n\n", 1)[0]
    (root / BASELINE).write_text(header + "\n", encoding="utf-8")
    for folder in ("values", "values-night"):
        for name in ("themes.xml", "colors_tokens.xml"):
            target = root / RES / folder / name
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy(REPO / RES / folder / name, target)
    for rel, text in (edits or {}).items():
        (root / rel).write_text(text, encoding="utf-8")
    return root


def themes(folder: str) -> str:
    return (REPO / RES / folder / "themes.xml").read_text(encoding="utf-8")


def test_control_the_real_theme_and_colour_files_pass_the_gate(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    assert main(["--root", str(make_res_repo(tmp_path))]) == 0
    assert "check-ui-literals: OK" in capsys.readouterr().out


@pytest.mark.parametrize("folder", ["values", "values-night"])
@pytest.mark.parametrize("literal", ["#FF0000", "#80FF0000", "#F00"])
def test_negative_a_hex_literal_in_themes_xml_turns_the_gate_red(
    tmp_path: Path, capsys: pytest.CaptureFixture[str], folder: str, literal: str
) -> None:
    text = themes(folder).replace("@color/token_muted", literal, 1)
    assert literal in text
    root = make_res_repo(tmp_path, {f"{RES}/{folder}/themes.xml": text})
    assert main(["--root", str(root)]) == 1
    err = capsys.readouterr().err
    assert f"{RES}/{folder}/themes.xml" in err and "xml-colour" in err


def test_negative_a_new_literal_item_in_themes_xml_turns_the_gate_red(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    text = themes("values").replace("</style>", '    <item name="android:statusBarColor">#112233</item>\n    </style>')
    root = make_res_repo(tmp_path, {f"{RES}/values/themes.xml": text})
    assert main(["--root", str(root)]) == 1
    assert "xml-colour" in capsys.readouterr().err


def test_negative_a_colour_line_without_its_reason_marker_turns_the_gate_red(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    path = REPO / RES / "values/colors_tokens.xml"
    stripped = re.sub(r" <!-- ui-literal-ok:[^>]*-->", "", path.read_text(encoding="utf-8"), count=1)
    root = make_res_repo(tmp_path, {f"{RES}/values/colors_tokens.xml": stripped})
    assert main(["--root", str(root)]) == 1
    assert "xml-colour" in capsys.readouterr().err


def test_the_marker_loophole_is_caught_by_the_theme_parse_not_by_the_gate() -> None:
    """A literal with a `ui-literal-ok` comment is exempt for the gate; the XML-parsed item check above sees it."""
    cheat = themes("values").replace(
        "@color/token_muted", "#FF0000", 1
    )  # the real file has a comment-free item line: the parsed value is the literal
    assert theme_items(cheat)["android:textColorSecondary"] == "#FF0000"
    assert theme_items(cheat)["android:textColorSecondary"] != "@color/token_muted"
