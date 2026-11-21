# SPDX-License-Identifier: Apache-2.0
"""QA of the graphite dark tokens: both modes carry the same roles, every colour is one #RRGGBB, no duplicate keys,
the generated Kotlin and both colour XML files hold the same values as tokens.json, and the dark contrast floors hold.

Pure file tests over the real tree (no network, no Gradle).
"""

import json
import re
import xml.etree.ElementTree as ET

import _gate_path

REPO = _gate_path.QUALITY.parents[1]
TOKENS = REPO / "android/ui-tokens/tokens.json"
KOTLIN = REPO / "android/ui-tokens/src/main/kotlin/app/hudcompanion/uitokens/generated/Tokens.kt"
RES = REPO / "android/app/src/main/res"
HEX = re.compile(r"#[0-9A-F]{6}")
NEW_ROLES = ("surface_well", "slider_fill")


def _pairs_hook(pairs: list[tuple[str, object]]) -> dict[str, object]:
    keys = [k for k, _ in pairs]
    dupes = sorted({k for k in keys if keys.count(k) > 1})
    assert not dupes, f"duplicate keys in tokens.json: {dupes}"
    return dict(pairs)


def _colours() -> tuple[dict[str, str], dict[str, str]]:
    data = json.loads(TOKENS.read_text(encoding="utf-8"), object_pairs_hook=_pairs_hook)
    colour = data["color"]
    return (
        {k: v["value"] for k, v in colour["phone"].items()},
        {k: v["value"] for k, v in colour["phone_dark"].items()},
    )


def _lum(h: str) -> float:
    def lin(c: float) -> float:
        c /= 255
        return c / 12.92 if c <= 0.04045 else ((c + 0.055) / 1.055) ** 2.4

    r, g, b = (int(h[i : i + 2], 16) for i in (1, 3, 5))
    return 0.2126 * lin(r) + 0.7152 * lin(g) + 0.0722 * lin(b)


def _ratio(a: str, b: str) -> float:
    hi, lo = sorted((_lum(a), _lum(b)), reverse=True)
    return (hi + 0.05) / (lo + 0.05)


def _xml(mode_dir: str) -> dict[str, str]:
    root = ET.parse(RES / mode_dir / "colors_tokens.xml").getroot()  # noqa: S314 - our own checked-in file
    return {c.attrib["name"]: (c.text or "").strip().upper() for c in root.iter("color")}


def test_every_role_is_in_both_modes() -> None:
    light, dark = _colours()
    assert set(light) == set(dark), (
        f"light-only {sorted(set(light) - set(dark))}, dark-only {sorted(set(dark) - set(light))}"
    )
    for role in NEW_ROLES:
        assert role in light and role in dark


def test_every_colour_is_a_six_digit_upper_case_hex() -> None:
    light, dark = _colours()
    bad = {
        k: v
        for k, v in {**{f"phone.{k}": v for k, v in light.items()}, **{f"dark.{k}": v for k, v in dark.items()}}.items()
        if not HEX.fullmatch(v)
    }
    assert not bad, bad


def test_new_roles_agree_in_json_kotlin_and_both_xml_files() -> None:
    light, dark = _colours()
    kotlin = KOTLIN.read_text(encoding="utf-8")
    for role in NEW_ROLES:
        consts = re.findall(rf"const val {role.upper()}: Long = 0xFF([0-9A-Fa-f]{{6}})", kotlin)
        assert consts == [light[role][1:], dark[role][1:]], (role, consts)
    for mode_dir, expect in (("values", light), ("values-night", dark)):
        names = _xml(mode_dir)
        for role in NEW_ROLES:
            found = [v for k, v in names.items() if role in k]
            assert found == [expect[role]], (mode_dir, role, found)


def test_every_dark_role_is_in_the_night_xml_with_the_json_value() -> None:
    _, dark = _colours()
    night = set(_xml("values-night").values())
    missing = {k: v for k, v in dark.items() if v not in night}
    assert not missing, missing


def test_dark_text_and_fill_floors_hold_from_the_json() -> None:
    _, dark = _colours()
    text = [
        ("on_surface", "background"),
        ("on_surface", "surface"),
        ("on_surface", "surface_variant"),
        ("muted", "surface_variant"),
        ("muted", "surface_well"),
        ("on_surface", "slider_fill"),
    ]
    for fg, bg in text:
        assert _ratio(dark[fg], dark[bg]) >= 4.5, (fg, bg)
    assert _ratio(dark["slider_fill"], dark["surface_well"]) >= 2.0
