# SPDX-License-Identifier: Apache-2.0
"""Literal rules of the no-literal gate (T1.368b): pure functions from a file's text to findings.

`kotlin_findings(text, roles)` lexes the source (kotlin_lexer.py: a literal inside a comment or a string is not a
finding, code inside a template is) and applies the dp/sp, radius, colour and font rules to the code view;
`xml_findings(path, text, roles)` does the same for resource XML with its comments blanked. A line that ends with a
comment `ui-literal-ok: <reason>` is exempt from the literal rules (a marker without a reason, or one that does not end
its line, is a finding of its own); the rules `reserved-role` and `marker` cannot be exempted or baselined.
"""

import re
from collections.abc import Iterable
from dataclasses import dataclass

from kotlin_lexer import Span, code_view, lex

Finding = tuple[int, str, str]  # (line, rule, message)

NUMBER = r"(?:0[xX][0-9A-Fa-f_]+|\d[\d_]*(?:\.\d+)?(?:[eE][+-]?\d+)?[fFL]?)"
_NUM = re.compile(rf"(?<![\w.]){NUMBER}")
_NUM_UNIT = re.compile(r"(?<![\w.])(?P<n>\d[\d_]*(?:\.\d+)?)[fF]?\s*\.\s*(?P<u>dp|sp)\b")
_SUM_UNIT = re.compile(r"\(\s*[\d.\s+\-*/fF_]*\d[\d.\s+\-*/fF_]*\)\s*\.\s*(?P<u>dp|sp)\b")
_CALL = re.compile(
    r"\b(?P<name>Dp|TextUnit|(?:Absolute)?RoundedCornerShape|CutCornerShape|CornerSize|Color(?:\s*\.\s*(?:rgb|argb|hsv|hsl))?)\s*\("
)
_NAMED = re.compile(
    r"\bColor\s*\.\s*(?:Black|DarkGray|Gray|LightGray|White|Red|Green|Blue|Yellow|Cyan|Magenta"
    r"|BLACK|DKGRAY|GRAY|LTGRAY|WHITE|RED|GREEN|BLUE|YELLOW|CYAN|MAGENTA)\b"
)
_FONT_FAMILY = re.compile(r"\bFontFamily\s*\(")
_FONT_SIZE = re.compile(rf"\bfontSize\s*=(?!=)\s*{NUMBER}")
_STRING_HEX = re.compile(r'"#(?:[0-9A-Fa-f]{3,4}|[0-9A-Fa-f]{6}|[0-9A-Fa-f]{8})"')
_XML_COMMENT = re.compile(r"<!--(?P<body>.*?)-->", re.DOTALL)
_XML_DIMEN = re.compile(r"(?<![\w.])-?(?P<n>\d+(?:\.\d+)?)(?:dp|sp|dip)\b")
_XML_HEX = re.compile(r"[\"'>]\s*#(?:[0-9A-Fa-f]{3,4}|[0-9A-Fa-f]{6}|[0-9A-Fa-f]{8})\s*[\"'<]")
_COLOUR_DIRS = re.compile(r"/res/(?:values|layout|drawable|color)[^/]*/")
_MARKER = re.compile(r"ui-literal-ok\b(?P<rest>.*)", re.DOTALL)
_WORD = re.compile(r"\w+")
_BLANK = re.compile(r"[^\n]")
# The composables screens call to draw a reserved role (exact PascalCase; `safeSurface` or `SAFE_SURFACE` still match).
SAFE_COMPOSABLES = frozenset({"SafeSurface"})


@dataclass(frozen=True)
class Roles:
    """Reserved role names as dotted paths (`safe.surface`)."""

    dotted: tuple[str, ...]

    @property
    def tokens(self) -> frozenset[str]:
        """Identifier spellings that name a role: `safeSurface`, `SAFE_SURFACE` -> `safesurface`."""
        return frozenset(name.replace(".", "").replace("_", "") for name in self.dotted)

    @property
    def in_text(self) -> re.Pattern[str]:
        spellings = [re.escape(name) for name in self.dotted] + [re.escape(n.replace(".", "_")) for n in self.dotted]
        return re.compile(r"(?<![\w.])(?:" + "|".join(spellings) + r")(?![\w])")


def line_of(text: str, offset: int) -> int:
    return text.count("\n", 0, offset) + 1


def is_zero(number: str) -> bool:
    try:
        return float(number.replace("_", "").rstrip("fFL")) == 0.0
    except ValueError:
        return False


def call_args(view: str, open_at: int) -> str:
    """The text between the parenthesis at `open_at` and its partner (to the end if there is none)."""
    depth = 0
    for index in range(open_at, len(view)):
        depth += {"(": 1, ")": -1}.get(view[index], 0)
        if depth == 0:
            return view[open_at + 1 : index]
    return view[open_at + 1 :]


def _has_number(args: str) -> bool:
    return _NUM.search(re.sub(r"(?<![\w.])0+(?:\.0+)?[fF]?\s*\.\s*dp\b", " ", args)) is not None


def _rule_of(name: str) -> tuple[str, str]:
    if name.startswith("Color"):
        return "colour-literal", f"{name.replace(' ', '')}( with a number: a colour comes from a token"
    if name in ("Dp", "TextUnit"):
        return "dp-sp-literal", f"{name}( with a number: a size comes from a token"
    return "radius-literal", f"{name}( with a number: a radius comes from a token"


def literal_findings(view: str) -> Iterable[Finding]:
    """Findings of the literal rules in a code view (comments and strings already blanked)."""
    for found in _NUM_UNIT.finditer(view):
        if not (found["u"] == "dp" and is_zero(found["n"])):
            yield line_of(view, found.start()), "dp-sp-literal", f"{found['n']}.{found['u']}: a size comes from a token"
    for found in _SUM_UNIT.finditer(view):
        yield line_of(view, found.start()), "dp-sp-literal", f"arithmetic on literals before .{found['u']}"
    for found in _CALL.finditer(view):
        if _has_number(call_args(view, found.end() - 1)):
            rule, message = _rule_of(found["name"])
            yield line_of(view, found.start()), rule, message
    for found in _NAMED.finditer(view):
        yield line_of(view, found.start()), "colour-named", f"{found.group()}: a colour comes from a token"
    for found in _FONT_FAMILY.finditer(view):
        yield line_of(view, found.start()), "font-literal", "FontFamily(: the font family comes from the theme"
    for found in _FONT_SIZE.finditer(view):
        yield line_of(view, found.start()), "font-literal", "fontSize = <number>: a text size comes from a token"


VIEW_RULES = ("view-literal", "colour-int", "kit-boundary", "theme-bypass")
GENERATED_PACKAGE = "app.hudcompanion.uitokens.generated"
# The generated token groups a theme may change (components.md 7.1, 10.1); `Hud`, `Reserved`, `CompanionPose` are fixed.
THEMEABLE_GROUPS = frozenset(
    ("Color", "Component", "Elevation", "FontScale", "Motion", "Opacity")
    + ("Radius", "Shape", "Size", "Space", "Stroke", "Type")
)
TOKEN_GROUPS = THEMEABLE_GROUPS | {"Hud", "Reserved", "CompanionPose"}
FIXED_READS = ("Size.TOUCH_MIN_DP", "Size.Phone.TOUCH_MIN_DP")  # the 48 dp touch-target floor (components.md 10.3)
_VIEW_CALL = re.compile(
    r"\b(?P<name>spPx|px|setPaddingRelative|setPadding|setTextSize|setStroke|setCornerRadius|setElevation|setDuration"
    r"|(?:Margin)?LayoutParams|Typeface\s*\.\s*create)\s*\("
)
_VIEW_PROP = re.compile(r"\b(?P<name>cornerRadius|elevation|duration|textSize)\s*=(?!=)(?P<rhs>[^\n;]*)")
_UNIT_CONST = re.compile(
    r"\bconst\s+val\s+(?P<name>\w+?(?<!_PER)_(?:DP|SP|PX|MS))\b\s*(?::\s*[\w.<>?]+\s*)?=(?!=)(?P<rhs>[^\n;]*)"
)
_HEX_INT = re.compile(r"(?<![\w.])0[xX](?P<digits>[0-9A-Fa-f_]+)[uUL]*(?!\w)")
_COLOUR_FN = re.compile(r"\bColor\s*\.\s*(?P<fn>parseColor|rgb|argb)\s*\(")
_KIT_CTOR = re.compile(
    r"(?<!\w)(?P<name>TextView|Button|ImageButton|Switch|EditText|ImageView|ProgressBar|SeekBar|CheckBox|RadioButton"
    r"|GradientDrawable|PopupMenu|AlertDialog\s*\.\s*Builder|Toast\s*\.\s*makeText)\s*\("
)
_MATERIAL3 = re.compile(r"^[ \t]*import[ \t]+androidx\.compose\.material3\b", re.MULTILINE)
_IMPORT = re.compile(
    r"^[ \t]*import[ \t]+(?P<path>[\w.]+?)(?P<star>\.\*)?(?:[ \t]+as[ \t]+(?P<alias>\w+))?[ \t]*$", re.MULTILINE
)
_CHAIN = re.compile(r"(?<![\w.])[A-Za-z_]\w*(?:[ \t]*\.[ \t]*[A-Za-z_]\w*)*")
_DOT = re.compile(r"\s*\.\s*")
_CONST_NAME = re.compile(r"[A-Z][A-Z0-9_]*")


def _top_level_args(args: str) -> list[str]:
    parts: list[str] = []
    depth = start = 0
    for index, char in enumerate(args):
        depth += {"(": 1, "[": 1, "{": 1, ")": -1, "]": -1, "}": -1}.get(char, 0)
        if char == "," and depth == 0:
            parts.append(args[start:index])
            start = index + 1
    return [*parts, args[start:]]


def _has_size_number(text: str) -> bool:
    return any(not is_zero(found.group()) for found in _NUM.finditer(text))


def view_literal_findings(view: str) -> Iterable[Finding]:
    """A number (other than zero) in a View size, radius, stroke, elevation, duration or font call, or unit constant."""
    for call in _VIEW_CALL.finditer(view):
        args = call_args(view, call.end() - 1)
        if call["name"].endswith("LayoutParams"):  # only width and height are sizes; the third argument is a weight
            args = ",".join(_top_level_args(args)[:2])
        if _has_size_number(args):
            name = re.sub(r"\s+", "", call["name"])
            yield line_of(view, call.start()), "view-literal", f"{name}( with a number: a size comes from a token"
    for assign in (*_VIEW_PROP.finditer(view), *_UNIT_CONST.finditer(view)):
        if _has_size_number(assign["rhs"]):
            yield line_of(view, assign.start()), "view-literal", f"{assign['name']} = <number>: it comes from a token"


def _reported_colour_calls(view: str) -> list[tuple[int, int]]:
    """Spans of the `Color(` / `Color.rgb(` calls the older rule `colour-literal` reports already."""
    spans = []
    for found in _CALL.finditer(view):
        args = call_args(view, found.end() - 1)
        if found["name"].startswith("Color") and _has_number(args):
            spans.append((found.start(), found.end() + len(args)))
    return spans


def colour_int_findings(view: str) -> Iterable[Finding]:
    """A colour kept as an int or built at run time: `0xAARRGGBB`, `Color.parseColor/rgb/argb` (not `TRANSPARENT`)."""
    taken = _reported_colour_calls(view)
    for hexint in _HEX_INT.finditer(view):
        inside = any(start <= hexint.start() < end for start, end in taken)
        if len(hexint["digits"].replace("_", "")) == 8 and not inside:
            yield line_of(view, hexint.start()), "colour-int", f"{hexint.group()}: a colour comes from a token"
    for call in _COLOUR_FN.finditer(view):
        if not any(start == call.start() for start, _ in taken):
            yield line_of(view, call.start()), "colour-int", f"Color.{call['fn']}(: a colour comes from a token"


def _generated_imports(view: str) -> tuple[dict[str, str | None], bool, list[tuple[int, list[str]]]]:
    """Generated token names by local name (None: a foreign import), a `generated.*` import, and const imports."""
    names: dict[str, str | None] = {}
    star = False
    reads: list[tuple[int, list[str]]] = []
    for found in _IMPORT.finditer(view):
        path, local = found["path"], found["alias"] or found["path"].rsplit(".", 1)[-1]
        if found["star"]:
            star = star or path == GENERATED_PACKAGE
        elif path.startswith(GENERATED_PACKAGE + "."):
            names[local] = target = path[len(GENERATED_PACKAGE) + 1 :]
            if _CONST_NAME.fullmatch(target.rsplit(".", 1)[-1]):
                reads.append((line_of(view, found.start()), target.split(".")))
        else:
            names[local] = None
    return names, star, reads


def token_reads(view: str) -> list[tuple[int, list[str]]]:
    """Every read of a generated token constant as (line, path below the generated package: `Space.Phone.S_DP`)."""
    names, star, reads = _generated_imports(view)
    body = _IMPORT.sub(lambda found: _BLANK.sub(" ", found.group()), view)
    for chain in _CHAIN.finditer(body):
        segs = _DOT.split(chain.group())
        path: list[str] = []
        if segs[:4] == GENERATED_PACKAGE.split("."):
            path = segs[4:]
        elif names.get(segs[0]):
            path = [*str(names[segs[0]]).split("."), *segs[1:]]
        elif star and segs[0] in TOKEN_GROUPS and segs[0] not in names:
            path = segs
        if path:
            reads.append((line_of(body, chain.start()), path))
    return reads


def _is_themeable(path: list[str]) -> bool:
    dotted = ".".join(path)
    fixed = any(dotted == name or dotted.startswith(name + ".") for name in FIXED_READS)
    return len(path) >= 2 and path[0] in THEMEABLE_GROUPS and path[1] != "Hud" and not fixed


def theme_bypass_findings(view: str) -> Iterable[Finding]:
    """A direct read of a themeable generated constant: the active theme cannot change it (components.md 10)."""
    for line, path in token_reads(view):
        if _is_themeable(path):
            yield line, "theme-bypass", f"{'.'.join(path[:3])}: read through KitStyle, a theme cannot change it here"


def kit_boundary_findings(view: str) -> Iterable[Finding]:
    """A platform widget, Material 3, `GradientDrawable` or the raw phone palette used outside `shell/kit/`."""
    for found in _KIT_CTOR.finditer(view):
        name = re.sub(r"\s+", "", found["name"])
        yield line_of(view, found.start()), "kit-boundary", f"{name}(: build it with a kit component"
    for found in _MATERIAL3.finditer(view):
        yield line_of(view, found.start()), "kit-boundary", "androidx.compose.material3: the kit draws, not Material 3"
    for line, path in token_reads(view):
        if len(path) >= 2 and path[0] == "Color" and path[1] in ("Phone", "PhoneDark"):
            yield line, "kit-boundary", f"Color.{path[1]}: a colour comes from KitStyle"


def view_rule_findings(view: str, rules: frozenset[str], string_hex_lines: set[int]) -> list[Finding]:
    """Findings of the View rules named in `rules`; a form `colour-literal` reports on that line is reported once."""
    by_rule = {
        "view-literal": view_literal_findings,
        "colour-int": colour_int_findings,
        "kit-boundary": kit_boundary_findings,
        "theme-bypass": theme_bypass_findings,
    }
    found = [item for name in VIEW_RULES if name in rules for item in by_rule[name](view)]
    return [f for f in found if not (f[1] == "colour-int" and f[0] in string_hex_lines and "parseColor" in f[2])]


def reserved_findings(
    view: str, strings: Iterable[tuple[int, str]], roles: Roles, bare_word: bool
) -> Iterable[Finding]:
    """A reserved role named in code (`Reserved`, `safeSurface`) or in a string (`safe.surface`): never allowed here."""
    tokens = roles.tokens
    for found in _WORD.finditer(view):
        word = found.group()
        if word in SAFE_COMPOSABLES:
            continue
        if (bare_word and word == "Reserved") or word.lower().replace("_", "") in tokens:
            yield (
                line_of(view, found.start()),
                "reserved-role",
                f"{word}: a reserved role is drawn only by the safe composables",
            )
    for start, piece in strings:
        for found in roles.in_text.finditer(piece):
            yield (
                line_of(view, start + found.start()),
                "reserved-role",
                f"{found.group()}: a reserved role is drawn only by the safe composables",
            )


def marker_lines(text: str, comments: Iterable[tuple[int, int, str]]) -> tuple[set[int], list[Finding]]:
    """Lines exempt through `ui-literal-ok: <reason>` at the end of the line, and the findings of bad markers."""
    exempt: set[int] = set()
    bad: list[Finding] = []
    for start, end, body in comments:
        found = _MARKER.search(body)
        if found is None:
            continue
        line = line_of(text, start + found.start())
        tail = text[end : text.find("\n", end) if text.find("\n", end) >= 0 else len(text)]
        reason = re.sub(r"(\*/|-->)\s*$", "", found["rest"]).strip()
        if line != line_of(text, max(start, end - 1)) or tail.strip():
            bad.append((line, "marker", "ui-literal-ok must be the last thing on its line"))
        elif not reason.startswith(":") or not reason[1:].strip():
            bad.append((line, "marker", "ui-literal-ok needs a reason: 'ui-literal-ok: <reason>'"))
        else:
            exempt.add(line)
    return exempt, bad


def _apply_exempt(findings: Iterable[Finding], exempt: set[int]) -> list[Finding]:
    return [f for f in findings if f[0] not in exempt or f[1] in ("reserved-role", "marker")]


def _kotlin_comments(text: str, spans: list[Span]) -> list[tuple[int, int, str]]:
    return [(s.start, s.end, text[s.start : s.end]) for s in spans if s.kind == "comment"]


@dataclass(frozen=True)
class FileRules:
    """Which rule families apply to one file: the tokens adapter has no literal rules, the safe composables may name
    reserved roles, `views` are the View rules of `VIEW_RULES` (the path policy is the caller's)."""

    literals: bool = True
    reserved: bool = True
    views: frozenset[str] = frozenset()


def kotlin_findings(text: str, roles: Roles, applies: FileRules | None = None) -> list[Finding]:
    """Findings of a Kotlin source under the rules of `applies` (default: every literal rule and the reserved roles)."""
    applies = applies or FileRules()
    spans = lex(text)
    view = code_view(text, spans)
    strings = [(s.start, text[s.start : s.end]) for s in spans if s.kind == "string"]
    found: list[Finding] = []
    if applies.literals:
        found += literal_findings(view)
        found += (
            (line_of(text, start), "colour-literal", "colour string: a colour comes from a token")
            for start, piece in strings
            if _STRING_HEX.fullmatch(piece)
        )
    found += view_rule_findings(view, applies.views, {f[0] for f in found if f[1] == "colour-literal"})
    exempt, bad = marker_lines(text, _kotlin_comments(text, spans))
    if applies.reserved:
        found += reserved_findings(view, strings, roles, bare_word=True)
    return sorted(set(_apply_exempt(found, exempt) + bad))


def xml_findings(path: str, text: str, roles: Roles) -> list[Finding]:
    comments = [(m.start(), m.end(), m["body"]) for m in _XML_COMMENT.finditer(text)]
    view = _XML_COMMENT.sub(lambda m: _BLANK.sub(" ", m.group()), text)
    found: list[Finding] = []
    for found_dimen in _XML_DIMEN.finditer(view):
        if not is_zero(found_dimen["n"]):
            message = f"{found_dimen.group()}: a size comes from a token"
            found.append((line_of(view, found_dimen.start()), "xml-dimen", message))
    if _COLOUR_DIRS.search(path):
        for found_hex in _XML_HEX.finditer(view):
            found.append((line_of(view, found_hex.start()), "xml-colour", "#hex colour: a colour comes from a token"))
    found += reserved_findings(view, [(0, view)], roles, bare_word=False)
    exempt, bad = marker_lines(text, comments)
    return sorted(set(_apply_exempt(found, exempt) + bad))
