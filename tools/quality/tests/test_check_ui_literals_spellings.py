# SPDX-License-Identifier: Apache-2.0
"""Adversarial forms for the no-literal gate: spellings it must catch, text it must ignore, known gaps (xfail)."""

import _gate_path  # noqa: F401 - puts tools/quality on sys.path
import pytest
from ui_literal_rules import Roles, kotlin_findings, xml_findings
from ui_literals_cases import ROLES

ROLE_SET = Roles(ROLES)
XML_BASE = "android/app/src/main/res/"

CAUGHT = [
    ("color-long-suffix", "val c = Color(0xFF112233L)\n", "colour-literal"),
    ("color-toint", "val c = Color(0xFF112233.toInt())\n", "colour-literal"),
    ("color-named-arg", "val c = Color(color = 0xFF112233)\n", "colour-literal"),
    ("color-multiline", "val c = Color(\n    0xFF112233\n)\n", "colour-literal"),
    ("color-float-channels", "val c = Color(red = 1f, green = 0f, blue = 0f)\n", "colour-literal"),
    ("color-qualified", "val c = androidx.compose.ui.graphics.Color(0xFF112233)\n", "colour-literal"),
    ("color-hsv", "val c = Color.hsv(10f, 1f, 1f)\n", "colour-literal"),
    ("color-string-tocolorint", 'val c = "#112233".toColorInt()\n', "colour-literal"),
    ("color-string-alpha", 'val c = Color.parseColor("#80112233")\n', "colour-literal"),
    ("dp-float-suffix", "val m = Modifier.padding(12f.dp)\n", "dp-sp-literal"),
    ("dp-decimal", "val m = Modifier.padding(12.5.dp)\n", "dp-sp-literal"),
    ("dp-space-before-dot", "val m = Modifier.padding(12 .dp)\n", "dp-sp-literal"),
    ("dp-newline-before-dot", "val m = Modifier.padding(12\n    .dp)\n", "dp-sp-literal"),
    ("dp-parenthesised", "val m = Modifier.padding((12).dp)\n", "dp-sp-literal"),
    ("dp-underscore", "val m = Modifier.padding(1_2.dp)\n", "dp-sp-literal"),
    ("dp-negative", "val m = Modifier.offset(x = -12.dp)\n", "dp-sp-literal"),
    ("dp-then-value", "val m = 12.dp.value\n", "dp-sp-literal"),
    ("dp-ctor-named", "val m = Dp(value = 12f)\n", "dp-sp-literal"),
    ("dp-ctor-int", "val m = Dp(12)\n", "dp-sp-literal"),
    ("dp-size", "val m = DpSize(12.dp, 3.dp)\n", "dp-sp-literal"),
    ("sp-plain", "val t = 14.sp\n", "dp-sp-literal"),
    ("radius-float", "val s = RoundedCornerShape(8f)\n", "radius-literal"),
    ("radius-corner-named", "val s = RoundedCornerShape(topStart = 8.dp, bottomEnd = 0.dp)\n", "radius-literal"),
    ("radius-percent", "val s = RoundedCornerShape(percent = 50)\n", "radius-literal"),
    ("radius-multiline", "val s = RoundedCornerShape(\n  8\n  .dp\n)\n", "radius-literal"),
    ("radius-absolute", "val s = AbsoluteRoundedCornerShape(8.dp)\n", "radius-literal"),
    ("radius-cut", "val s = CutCornerShape(8.dp)\n", "radius-literal"),
    ("radius-nested-corner-size", "val s = RoundedCornerShape(CornerSize(8.dp))\n", "radius-literal"),
    ("font-size-tight", "Text(fontSize=14.sp)\n", "font-literal"),
    ("font-size-multiline", "Text(\n  fontSize =\n    14.sp\n)\n", "font-literal"),
    ("font-size-parenthesised", "Text(fontSize = (14).sp)\n", "dp-sp-literal"),
    ("in-template", 'val s = "x ${Modifier.padding(16.dp)}"\n', "dp-sp-literal"),
    ("in-nested-template", 'val s = "a ${"b ${16.dp}"}"\n', "dp-sp-literal"),
    ("in-raw-template", 'val s = """a ${16.dp} b"""\n', "dp-sp-literal"),
    ("after-slashes-in-string", 'val u = "http://x"; val m = 16.dp\n', "dp-sp-literal"),
    ("after-block-opener-in-string", 'val a = "/*"\nval m = 16.dp\nval b = "*/"\n', "dp-sp-literal"),
    ("after-brace-in-string", 'val s = "}"; val m = 16.dp\n', "dp-sp-literal"),
    ("after-brace-char", "val c = '{'; val m = 16.dp\n", "dp-sp-literal"),
    ("after-template-braces", 'val s = "${mapOf(1 to 2)}"; val m = 16.dp\n', "dp-sp-literal"),
    ("after-unterminated-string", 'val s = "abc\nval m = 16.dp\n', "dp-sp-literal"),
    ("crlf-line-endings", "val a = 1\r\nval m = 16.dp\r\n", "dp-sp-literal"),
    ("tab-before-dot", "val m = 16\t.dp\n", "dp-sp-literal"),
    ("marker-previous-line", "// ui-literal-ok: x\nval m = 16.dp\n", "dp-sp-literal"),
    ("marker-next-line", "val m = 16.dp\n// ui-literal-ok: x\n", "dp-sp-literal"),
    ("marker-upper-case", "val m = 16.dp // UI-LITERAL-OK: x\n", "dp-sp-literal"),
    ("marker-lookalike", "val m = 16.dp // ui-literal-okay: x\n", "dp-sp-literal"),
    ("marker-colon-only", "val m = 16.dp // ui-literal-ok:\n", "marker"),
    ("reserved-upper-const", "val c = SAFE_SURFACE\n", "reserved-role"),
    ("reserved-pascal-status", "val c = StatusCritical\n", "reserved-role"),
    ("reserved-underscored-string", 'val c = "status_critical"\n', "reserved-role"),
    ("reserved-backtick", "val c = `safeSurface`\n", "reserved-role"),
    ("reserved-map-lookup", 'val c = tokens["safe.surface"]\n', "reserved-role"),
    ("reserved-import", "import app.hudcompanion.uitokens.generated.Reserved\n", "reserved-role"),
    ("reserved-cue-field", "val c = cueListening\n", "reserved-role"),
]

IGNORED = [
    ("kdoc-with-everything", "/** Color(0xFF112233) 16.dp FontFamily(x) safe.surface */\nfun f() = Unit\n"),
    ("trailing-comment", "val a = 1 // 16.dp Color.Red\n"),
    ("multiline-block-comment", "/* padding(16.dp)\n Color.Red\n*/\nval a = 1\n"),
    ("string-with-everything", 'val s = "16.dp Color.Red #112233 Color(0xFF)"\n'),
    ("color-unspecified", "val c = Color.Unspecified\n"),
    ("circle-shape", "val s = CircleShape\n"),
    ("font-size-compare", "val b = style.fontSize == 14\n"),
    ("cue-composable", "Cue(state = CueState.Listening)\n"),
    ("wildcard-import-of-tokens", "import app.hudcompanion.uitokens.generated.*\n"),
    ("marker-in-doc-block", "val m = 16.dp /** ui-literal-ok: x */\n"),
    ("marker-covers-all-on-its-line", "val m = 16.dp; val c = Color(0xFF)  // ui-literal-ok: x\n"),
]

XML_CAUGHT = [
    ("dimen-float", "values/d.xml", '<dimen name="x">12.5dp</dimen>', "xml-dimen"),
    ("dimen-sp", "values/d.xml", '<dimen name="x">12sp</dimen>', "xml-dimen"),
    ("dimen-dip", "values/d.xml", '<dimen name="x">12dip</dimen>', "xml-dimen"),
    ("dimen-negative", "values/d.xml", '<dimen name="x">-12dp</dimen>', "xml-dimen"),
    ("dimen-attr-single-quote", "layout/m.xml", "<View android:layout_width='12dp'/>", "xml-dimen"),
    ("dimen-multiline-tag", "layout/m.xml", '<View\n android:layout_width="12dp"\n/>', "xml-dimen"),
    ("dimen-ten", "values/d.xml", '<dimen name="x">10dp</dimen>', "xml-dimen"),
    ("dimen-half", "values/d.xml", '<dimen name="x">0.5dp</dimen>', "xml-dimen"),
    ("colour-argb", "values/c.xml", '<color name="x">#FF112233</color>', "xml-colour"),
    ("colour-rgb-short", "values/c.xml", '<color name="x">#123</color>', "xml-colour"),
    ("colour-attr", "layout/m.xml", '<View android:background="#112233"/>', "xml-colour"),
    ("colour-attr-single-quote", "layout/m.xml", "<View android:background='#112233'/>", "xml-colour"),
    ("colour-drawable-night-qualifier", "drawable-night-v26/d.xml", '<solid android:color="#112233"/>', "xml-colour"),
    ("colour-values-night", "values-night/c.xml", '<color name="x">#112233</color>', "xml-colour"),
    ("colour-layout-land", "layout-land/m.xml", '<View android:background="#112233"/>', "xml-colour"),
    ("colour-color-dir", "color/s.xml", '<item android:color="#112233"/>', "xml-colour"),
    ("colour-theme-item", "values/themes.xml", '<item name="colorPrimary">#112233</item>', "xml-colour"),
    ("colour-text-on-own-lines", "values/c.xml", '<color name="x">\n  #112233\n</color>', "xml-colour"),
    (
        "colour-vector-fill",
        "drawable/ic.xml",
        '<path android:fillColor="#FFFFFF" android:pathData="M0,0"/>',
        "xml-colour",
    ),
    ("reserved-name", "values/c.xml", '<color name="safe_surface">@color/x</color>', "reserved-role"),
]

XML_IGNORED = [
    ("comment-dimen", "values/d.xml", "<!-- 12dp -->"),
    ("comment-multiline", "values/d.xml", "<!--\n 12dp\n #112233\n-->"),
    ("zero-float", "values/d.xml", '<dimen name="x">0.0dp</dimen>'),
    ("comment-reserved", "values/c.xml", "<!-- safe_surface -->"),
]


@pytest.mark.parametrize(("source", "rule"), [c[1:] for c in CAUGHT], ids=[c[0] for c in CAUGHT])
def test_kotlin_spelling_is_found(source: str, rule: str) -> None:
    assert rule in {f[1] for f in kotlin_findings(source, ROLE_SET)}


@pytest.mark.parametrize("source", [c[1] for c in IGNORED], ids=[c[0] for c in IGNORED])
def test_kotlin_text_that_is_not_a_literal_is_ignored(source: str) -> None:
    assert kotlin_findings(source, ROLE_SET) == []


@pytest.mark.parametrize(("sub", "source", "rule"), [c[1:] for c in XML_CAUGHT], ids=[c[0] for c in XML_CAUGHT])
def test_xml_spelling_is_found(sub: str, source: str, rule: str) -> None:
    assert rule in {f[1] for f in xml_findings(XML_BASE + sub, source, ROLE_SET)}


@pytest.mark.parametrize(("sub", "source"), [c[1:] for c in XML_IGNORED], ids=[c[0] for c in XML_IGNORED])
def test_xml_text_that_is_not_a_literal_is_ignored(sub: str, source: str) -> None:
    assert xml_findings(XML_BASE + sub, source, ROLE_SET) == []


def test_marker_line_is_a_finding_count_of_one_for_a_bad_marker() -> None:
    found = kotlin_findings("val m = 16.dp // ui-literal-ok\n", ROLE_SET)
    assert [f[1] for f in found] == ["dp-sp-literal", "marker"]


def test_finding_lines_are_exact_across_template_and_raw_string() -> None:
    source = 'val a = """\nx\n"""\nval b = "${1}"\nval m = 16.dp\n'
    assert [f[0] for f in kotlin_findings(source, ROLE_SET)] == [5]


def test_calling_the_safe_surface_composable_is_not_a_reserved_role_read() -> None:
    assert kotlin_findings("SafeSurface { Text(x) }\n", ROLE_SET) == []


def test_importing_the_safe_surface_composable_is_not_a_reserved_role_read() -> None:
    assert kotlin_findings("import app.hudcompanion.shell.SafeSurface\n", ROLE_SET) == []


@pytest.mark.parametrize("name", ["safeSurface", "SAFE_SURFACE", "Safesurface", "safe_surface"])
def test_other_spellings_of_the_safe_surface_role_stay_reserved(name: str) -> None:
    assert [f[1] for f in kotlin_findings(f"val c = {name}\n", ROLE_SET)] == ["reserved-role"]


@pytest.mark.xfail(reason="known gap: named font-family constants are not matched", strict=False)
@pytest.mark.parametrize("source", ["val f = FontFamily.Monospace\n", "Text(fontFamily = FontFamily.Serif)\n"])
def test_named_font_family_constant_is_found(source: str) -> None:
    assert "font-literal" in {f[1] for f in kotlin_findings(source, ROLE_SET)}


@pytest.mark.xfail(reason="known gap: an import alias hides the Color constructor", strict=False)
def test_aliased_color_constructor_is_found() -> None:
    source = "import androidx.compose.ui.graphics.Color as C\nval c = C(0xFF112233)\n"
    assert "colour-literal" in {f[1] for f in kotlin_findings(source, ROLE_SET)}


@pytest.mark.xfail(reason="known gap: a hex number kept in a constant and passed to Color is not matched", strict=False)
def test_hex_constant_passed_to_color_is_found() -> None:
    assert kotlin_findings("val BG = 0xFF112233\nval c = Color(BG)\n", ROLE_SET) != []


@pytest.mark.xfail(
    reason="known gap: a colour in a raw string or inside longer string text is not matched", strict=False
)
@pytest.mark.parametrize("source", ['val c = """#112233"""\n', 'val c = "background: #112233"\n'])
def test_hex_colour_in_other_string_shapes_is_found(source: str) -> None:
    assert kotlin_findings(source, ROLE_SET) != []


@pytest.mark.xfail(reason="known gap: the em unit is a text-size literal that is not matched", strict=False)
def test_em_literal_is_found() -> None:
    assert kotlin_findings("val t = 1.5.em\n", ROLE_SET) != []


@pytest.mark.xfail(reason="known gap: px dimensions in resource XML are not matched", strict=False)
def test_xml_px_dimension_is_found() -> None:
    assert xml_findings(XML_BASE + "values/d.xml", '<dimen name="x">12px</dimen>', ROLE_SET) != []
