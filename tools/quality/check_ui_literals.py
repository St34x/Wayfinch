#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""No-literal gate for the phone UI (T1.368b, design system section 9.9): sizes, radii, colours, fonts via tokens.

Scope (files from `git ls-files`, tracked and new): `android/<module>/src/main/**/*.kt`,
`android/modules/<id>/src/main/**/*.kt` and the resource XML under their `res/`, and the `app` debug sources
(`android/app/src/debug/`, except the five NR-8 = C debug screens). Excluded: `android/third_party/`, the generated
`ui-tokens` directory, the theme
data under `android/ui-tokens/themes/`, Gradle `build/` output; tests are outside `src/main`.
Rules (ui_literal_rules.py, lexer: kotlin_lexer.py):
  dp-sp-literal  a number before `.dp` / `.sp`, `Dp(` / `TextUnit(` with a number (`0.dp` is allowed)
  radius-literal `RoundedCornerShape(` / `CornerSize(` with a number
  colour-literal `Color(` with a number, `Color.rgb(...)`, a `"#RRGGBB"` string;  colour-named  `Color.Red` etc.
  font-literal   `FontFamily(`, `fontSize = <number>`
  xml-dimen      `<number>dp|sp` in resource XML;  xml-colour  `#RGB..#AARRGGBB` in res/values|layout|drawable|color
  reserved-role  a reserved security role (`semantic.reserved` of android/ui-tokens/tokens.json) named outside
                 `SafeSurface.kt` / `Cue.kt` of `:shell`
  marker         `ui-literal-ok` without a reason or not at the end of its line
View rules (design system 7.1; only in the phone UI files: `UI_PATHS` or a file that imports android.view / widget):
  view-literal   a number other than 0 in `px(`, `spPx(`, `setPadding(`, `setTextSize(`, `setStroke(`, `LayoutParams(`
                 width / height, `cornerRadius =`, `elevation =`, `duration =`, ..., or in `const val *_DP|_SP|_PX|_MS`
  colour-int     `0xAARRGGBB`, `Color.parseColor/rgb/argb` (`Color.TRANSPARENT` is allowed)
  kit-boundary   outside `shell/kit/`: platform widget constructors, `GradientDrawable(`, `AlertDialog.Builder(`,
                 `Toast.makeText(`, `PopupMenu(`, a `Color.Phone` / `Color.PhoneDark` read, a Material 3 import
                 (allowed by path: the mirror renderers, the NR-8 = C screens)
  theme-bypass   a read of a themeable generated token constant outside `KitStyle` and `ThemeLoader` (allowed: `Hud.*`,
                 `Reserved.*`, the 48 dp touch floor)
A form an older rule reports already (`Color(0xFF..)`, `Color.rgb(1, 2, 3)`, a hex string in `Color.parseColor`) is
reported once, by the older rule.
Allowed: `Color.Transparent`, `Dp.Hairline`, `Dp.Unspecified`, a generated constant followed by `.dp`, the tokens
adapter
file (literal rules only) and a line that ends with `ui-literal-ok: <reason>`. `reserved-role` and `marker` are
never exempt and never baselined. Baseline (ratchet): `<path>::<rule>:<count> # <id>` in blocks (id: `T<n>.<n>`,
`DS-<n>` or `NR-8`); a count above the entry fails, below it must be lowered, an entry without findings is stale.

Usage: check_ui_literals.py [--root DIR] [--baseline FILE]   Exit: 0 OK, 1 findings, 2 cannot check.
"""

import argparse
import json
import re
import shutil
import subprocess
import sys
from collections import Counter
from pathlib import Path

from check_size import ConfigError, Entry
from ui_literal_rules import VIEW_RULES, FileRules, Finding, Roles, kotlin_findings, xml_findings

GIT = shutil.which("git") or "git"
TOKENS = "android/ui-tokens/tokens.json"
ADAPTER = "android/shell/src/main/kotlin/app/hudcompanion/shell/TokenAdapter.kt"
SAFE_FILES = re.compile(r"android/shell/src/main/.*/(?:SafeSurface|Cue)\.kt")
IN_SCOPE = re.compile(
    r"android/(?:modules/)?[^/]+/src/main/.+\.(?:kt|xml)|android/app/src/debug/(?:kotlin|res)/.+\.(?:kt|xml)"
)
RES_XML = re.compile(r"android/(?:modules/)?[^/]+/src/(?:main|debug)/res/.+\.xml")
EXCLUDED = re.compile(
    r"android/third_party/|android/ui-tokens/src/main/kotlin/.*/generated/|android/ui-tokens/themes/"
    r"|android/(?:modules/)?[^/]+/build/"
)
NEVER_BASELINED = ("reserved-role", "marker")
APP = "android/app/src/"
# The phone UI source set (the View rules apply here; a file elsewhere joins by importing android.view / widget).
UI_PATHS = re.compile(
    r"android/shell/src/main/.+\.kt|android/app/src/main/kotlin/app/hudcompanion/(?:ui|enroll|shell)/.+\.kt"
    r"|android/app/src/debug/kotlin/.+\.kt|android/ui-tokens/src/main/.+\.kt"
)
VIEW_IMPORT = re.compile(r"^[ \t]*import[ \t]+android\.(?:view|widget)\.", re.MULTILINE)
KIT_DIR = "android/shell/src/main/kotlin/app/hudcompanion/shell/kit/"
# The only files that read a themeable token constant directly (components.md 7.1, 10.2).
THEME_READERS = (
    KIT_DIR + "KitStyle.kt",
    "android/ui-tokens/src/main/kotlin/app/hudcompanion/uitokens/ThemeLoader.kt",
)
# Pixel art of the glasses screen: allowed to build drawables and views (by path).
MIRROR_FILES = tuple(
    f"{APP}main/kotlin/app/hudcompanion/ui/home/{name}.kt"
    for name in ("GlassesPictureView", "CopyDrawing", "DotDigits")
)
# NR-8 = C (operator, 2026-11-15): plain-widget screens stay as they are (components.md 5, 7.1).
NR8_DEBUG_SCREENS = tuple(
    f"{APP}debug/kotlin/app/hudcompanion/debug/{name}.kt"
    for name in (
        "LinkSettingsActivity",
        "AboutActivity",
        "proto/PrototypeActivity",
        "proto/TryAgainBanner",
        "proto/ReEnrolDialog",
    )
)
NR8_SCREENS = (
    f"{APP}main/kotlin/app/hudcompanion/enroll/EnrollActivity.kt",
    f"{APP}main/kotlin/app/hudcompanion/ui/StorageErrorActivity.kt",
    *NR8_DEBUG_SCREENS,
)
BLOCK_ID = r"T\d+\.\d+[a-z]?|DS-\d+|NR-\d+"
BASELINE_LINE = re.compile(rf"(?P<key>\S+):(?P<limit>\d+)\s+#\s*(?P<task>{BLOCK_ID})(?:\s.*)?")
BLOCK_HEADER = re.compile(rf"#\s*(?P<task>{BLOCK_ID})\b.*")


def git(cwd: Path, *args: str) -> str:
    try:
        done = subprocess.run([GIT, "-C", str(cwd), *args], capture_output=True, check=True)  # noqa: S603 - fixed argv
    except (OSError, subprocess.CalledProcessError) as exc:
        raise ConfigError(f"git {args[0]} failed under {cwd}: {exc}") from exc
    return done.stdout.decode("utf-8", "replace")


def git_files(root: Path) -> list[str]:
    out = git(root, "ls-files", "-z", "--cached", "--others", "--exclude-standard")
    return sorted({name for name in out.split("\0") if name})


def in_scope(path: str) -> bool:
    return IN_SCOPE.fullmatch(path) is not None and EXCLUDED.search(path) is None and path not in NR8_DEBUG_SCREENS


def rules_for(path: str, text: str = "") -> frozenset[str]:
    """The View rules of one file: none outside the phone UI, else all four less what its path is allowed."""
    if UI_PATHS.fullmatch(path) is None and VIEW_IMPORT.search(text) is None:
        return frozenset()
    rules = set(VIEW_RULES)
    if path in THEME_READERS:
        rules.discard("theme-bypass")
    if path.startswith(KIT_DIR) or path in MIRROR_FILES or path in NR8_SCREENS:
        rules.discard("kit-boundary")
    return frozenset(rules)


def parse_baseline(text: str) -> dict[str, Entry]:
    """`check_size.parse_baseline` with this gate's block ids: `T<n>.<n>`, a design-system task `DS-<n>`, `NR-<n>`."""
    entries: dict[str, Entry] = {}
    block = None
    for number, raw in enumerate(text.splitlines(), 1):
        line = raw.strip()
        if not line or line.startswith("#"):
            header = BLOCK_HEADER.fullmatch(line)
            block = header["task"] if header else (block if line else None)
            continue
        entry = BASELINE_LINE.fullmatch(line)
        if not entry:
            raise ConfigError(f"baseline line {number}: expected '<path>::<rule>:<count> # <task id>': {line}")
        if block is None:
            raise ConfigError(f"baseline line {number}: entry outside a '# <task id>' block: {line}")
        if entry["task"] != block:
            raise ConfigError(f"baseline line {number}: id {entry['task']} inside block {block}")
        if entry["key"] in entries:
            raise ConfigError(f"baseline line {number}: duplicate entry {entry['key']}")
        entries[entry["key"]] = Entry(int(entry["limit"]), entry["task"])
    return entries


def load_roles(root: Path) -> Roles:
    """The reserved roles: every leaf below `semantic.reserved` of the token file, as `group.name`."""
    try:
        reserved = json.loads((root / TOKENS).read_text(encoding="utf-8"))["semantic"]["reserved"]
        names = tuple(f"{group}.{name}" for group, leaves in sorted(reserved.items()) for name in sorted(leaves))
    except (OSError, ValueError, KeyError, TypeError, AttributeError) as exc:
        raise ConfigError(f"cannot read the reserved roles from {TOKENS}: {exc!r}") from exc
    if not names:
        raise ConfigError(f"{TOKENS}: semantic.reserved holds no role")
    return Roles(names)


def check_file(path: str, text: str, roles: Roles) -> list[Finding]:
    if RES_XML.fullmatch(path):
        return xml_findings(path, text, roles)
    rules = FileRules(
        literals=path != ADAPTER, reserved=SAFE_FILES.fullmatch(path) is None, views=rules_for(path, text)
    )
    return kotlin_findings(text, roles, rules)


def scan(root: Path) -> tuple[dict[str, list[Finding]], int]:
    roles = load_roles(root)
    found: dict[str, list[Finding]] = {}
    scanned = 0
    for path in git_files(root):
        full = root / path
        if not in_scope(path) or full.is_symlink() or not full.is_file():
            continue
        scanned += 1
        findings = check_file(path, full.read_text(encoding="utf-8", errors="replace"), roles)
        if findings:
            found[path] = findings
    return found, scanned


def judge(found: dict[str, list[Finding]], baseline: dict[str, int]) -> list[str]:
    """Error lines: new findings, grown counts, entries to lower or remove."""
    errors: list[str] = []
    counts: Counter[str] = Counter()
    for path, findings in found.items():
        for line, rule, message in findings:
            key = f"{path}::{rule}"
            counts[key] += 1
            if rule in NEVER_BASELINED or key not in baseline:
                errors.append(f"{path}:{line}: {rule}: {message}")
    for key, allowed in sorted(baseline.items()):
        errors += _ratchet(key, allowed, counts[key])
    return errors


def _ratchet(key: str, allowed: int, actual: int) -> list[str]:
    if key.rsplit("::", 1)[-1] in NEVER_BASELINED:
        return [f"baseline entry {key}: this rule cannot be baselined"]
    if actual > allowed:
        return [f"{key}: {actual} findings, baseline allows {allowed} (grew)"]
    if actual == 0:
        return [f"stale baseline entry {key}: no findings - remove it"]
    if actual < allowed:
        return [f"{key}: {actual} findings, baseline allows {allowed}: lower the entry to {actual}"]
    return []


def run(root: Path, baseline_file: Path) -> int:
    try:
        text = baseline_file.read_text(encoding="utf-8")
    except OSError as exc:
        raise ConfigError(f"cannot read {baseline_file}: {exc}") from exc
    baseline = {key: entry.limit for key, entry in parse_baseline(text).items()}
    found, scanned = scan(root)
    if scanned == 0:
        raise ConfigError(f"no phone UI source found under {root}")
    errors = judge(found, baseline)
    sys.stderr.writelines(f"check-ui-literals: error: {error}\n" for error in errors)
    if errors:
        sys.stderr.write(f"check-ui-literals: FAILED ({len(errors)} error(s))\n")
        return 1
    total = sum(len(v) for v in found.values())
    sys.stdout.write(f"check-ui-literals: OK ({scanned} files, {total} baselined finding(s))\n")
    return 0


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="No-literal gate for the phone UI (design system 9.9).")
    parser.add_argument("--root", type=Path, help="repository top (default: git top of the current directory)")
    parser.add_argument(
        "--baseline", type=Path, help="ratchet (default: <root>/tools/quality/ui-literals-baseline.txt)"
    )
    args = parser.parse_args(argv)
    try:
        root = args.root or Path(git(Path.cwd(), "rev-parse", "--show-toplevel").strip())
        return run(root, args.baseline or root / "tools/quality/ui-literals-baseline.txt")
    except ConfigError as exc:
        sys.stderr.write(f"check-ui-literals: {exc}\n")
        return 2


if __name__ == "__main__":
    sys.exit(main())
