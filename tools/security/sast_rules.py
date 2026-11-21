# SPDX-License-Identifier: Apache-2.0
"""The rule guard of the SAST runner: runs before every scan and ends in `SecurityError` (exit 2) when the rules
directory is not exactly what the project wrote. It is a tripwire against a vendored third-party rule set, not a proof
of provenance. The raw text keeps the SPDX header, the licence tripwires and no control character (tab and newline
aside). Each file is then parsed by PyYAML (pinned in requirements-dev.txt) with `_StrictLoader`, which refuses
duplicate keys, anchors, aliases, merge keys and every explicit tag, and the tree is checked as a whole: top level
exactly `rules`, each rule a mapping with the keys of `_RULE` only, each pattern operator a one-key mapping from
`_OPERATORS` (nested operators likewise), every leaf a string. No allowlist holds a key that narrows the files a rule
applies to (`paths`, `include`, `exclude`, `options`), and such a key is refused anywhere, `metadata` included.
opengrep never reads a rule file: the runner hands it only `write_config`, the validated tree as sorted JSON in a
private 0600 file, so what it runs is what the guard checked. Rule ids are `wayfinch.` and `a-z0-9-` only. The runner
also refuses a report entry whose rule id the guard did not return, or whose severity differs from the guard's."""

import json
import os
import re
from collections.abc import Callable
from pathlib import Path
from typing import Any, NamedTuple

import yaml
from common import SecurityError

SEVERITIES = ("ERROR", "WARNING", "INFO")
ID_PREFIX = "wayfinch."
SPDX_LINE = "# SPDX-License-Identifier: Apache-2.0"
SPDX_LINES = 5
TRIPWIRES = (
    "Semgrep Rules License",
    "Commons Clause",
    "GNU Affero",
    "AGPL",
    "semgrep.dev/r/",
    "semgrep.dev/p/",
)
_ID_SHAPE = re.compile(r"wayfinch\.[a-z0-9-]+")
_CONTROL = re.compile(r"[\x00-\x08\x0b-\x1f\x7f]")
_MERGE = "tag:yaml.org,2002:merge"
_SCOPE_KEYS = frozenset(("paths", "include", "exclude", "options"))
_FORMULA = frozenset(("pattern", "patterns", "pattern-either", "pattern-regex"))
_TAINT = frozenset(("pattern-sources", "pattern-sinks", "pattern-sanitizers"))
_RULE = frozenset(("id", "languages", "severity", "message", "mode", "metadata")) | _FORMULA | _TAINT
_REQUIRED = ("id", "languages", "severity", "message")
_OPERATORS = _FORMULA | frozenset((
    "pattern-not",
    "pattern-inside",
    "pattern-not-inside",
    "pattern-not-regex",
    "metavariable-regex",
    "metavariable-pattern",
    "metavariable-comparison",
    "focus-metavariable",
))
_METAVARIABLE = {
    "metavariable-regex": (frozenset(("metavariable", "regex")), frozenset(("metavariable", "regex"))),
    "metavariable-comparison": (frozenset(("metavariable", "comparison")), frozenset(("comparison",))),
    "metavariable-pattern": (frozenset(("metavariable", "language")) | _FORMULA, frozenset(("metavariable",))),
}


class Guarded(NamedTuple):
    severities: dict[str, str]  # {rule id: severity}, sorted by id
    config: str  # the validated rules of every file as one canonical JSON document


class _StrictLoader(yaml.SafeLoader):
    """SafeLoader without the YAML features that let a file say more than its tree shows."""

    def compose_node(self, parent: Any, index: Any) -> Any:
        peek: Callable[[], yaml.Event] = self.peek_event  # untyped in the stubs; it returns the next parser event
        event = peek()
        if isinstance(event, yaml.AliasEvent) or getattr(event, "anchor", None) is not None:
            raise SecurityError(f"a YAML anchor or alias is not allowed in a rule file ({event.start_mark})")
        if getattr(event, "tag", None) is not None:
            raise SecurityError(f"an explicit YAML tag is not allowed in a rule file ({event.start_mark})")
        return super().compose_node(parent, index)

    def construct_mapping(self, node: Any, deep: bool = False) -> Any:
        seen = set()
        for key_node, _ in node.value:
            if key_node.tag == _MERGE:
                raise SecurityError(f"a YAML merge key is not allowed in a rule file ({key_node.start_mark})")
            key = self.construct_object(key_node, deep=True)
            if not isinstance(key, str):
                raise SecurityError(f"a mapping key must be a string, not {key!r} ({key_node.start_mark})")
            if key in seen:
                raise SecurityError(f"the key {key!r} is defined twice in one mapping ({key_node.start_mark})")
            seen.add(key)
        return super().construct_mapping(node, deep=deep)


def _rule_files(rules: Path) -> list[Path]:
    if rules.is_symlink() or not rules.is_dir():
        raise SecurityError(f"rules directory {rules} is missing or not a directory")
    entries = sorted(rules.iterdir())
    for entry in entries:
        if entry.is_symlink() or not entry.is_file() or entry.suffix != ".yaml":
            raise SecurityError(f"{entry}: only regular *.yaml files may be in the rules directory")
    if not entries:
        raise SecurityError(f"rules directory {rules} holds no rule file")
    return entries


def _check_text(name: str, text: str) -> None:
    """The licence header and tripwires (comments, so not in the tree) and no control character."""
    if SPDX_LINE not in text.split("\n")[:SPDX_LINES]:
        raise SecurityError(f"{name}: `{SPDX_LINE}` is missing from the first {SPDX_LINES} lines")
    for tripwire in TRIPWIRES:
        if tripwire in text:
            raise SecurityError(f"{name}: contains the licence tripwire {tripwire!r}")
    if _CONTROL.search(text):
        raise SecurityError(f"{name}: a control character is not allowed in a rule file")


def _string(where: str, value: Any) -> str:
    if not isinstance(value, str) or not value:
        raise SecurityError(f"{where}: must be a non-empty string, not {value!r}")
    return value


def _mapping(where: str, value: Any, allowed: frozenset[str] | None) -> dict[str, Any]:
    """A mapping whose keys are on `allowed` (None: any key but a scope key)."""
    if not isinstance(value, dict):
        raise SecurityError(f"{where}: must be a mapping, not {type(value).__name__}")
    for key in value:
        if key in _SCOPE_KEYS:
            raise SecurityError(f"{where}: a scope key ({key}) is not allowed in a rule file")
        if allowed is not None and key not in allowed:
            raise SecurityError(f"{where}: the key {key!r} is not an allowed rule key here")
    return value


def _items(where: str, value: Any) -> list[Any]:
    if not isinstance(value, list) or not value:
        raise SecurityError(f"{where}: must be a non-empty list")
    return value


def _operator(where: str, item: Any, allowed: frozenset[str] = _OPERATORS) -> None:
    """One pattern operator: a mapping with exactly one key from `allowed`."""
    if len(_mapping(where, item, allowed)) != 1:
        raise SecurityError(f"{where}: a pattern operator has exactly one key, not {sorted(item)}")
    ((key, value),) = item.items()
    _operand(f"{where}.{key}", key, value)


def _operand(where: str, key: str, value: Any) -> None:
    if key in ("patterns", "pattern-either"):
        for number, item in enumerate(_items(where, value)):
            _operator(f"{where}[{number}]", item)
    elif key == "focus-metavariable":
        for number, name in enumerate(value if isinstance(value, list) else [value]):
            _string(f"{where}[{number}]", name)
    elif key in _METAVARIABLE:
        allowed, required = _METAVARIABLE[key]
        body = _mapping(where, value, allowed)
        formulas = sorted(body.keys() & _FORMULA)
        if not required <= body.keys() or len(formulas) != (key == "metavariable-pattern"):
            raise SecurityError(f"{where}: needs {', '.join(sorted(required))} (and one pattern for a pattern)")
        for name in body.keys() - _FORMULA:
            _string(f"{where}.{name}", body[name])
        for name in formulas:
            _operand(f"{where}.{name}", name, body[name])
    else:
        _string(where, value)


def _metadata(where: str, value: Any) -> None:
    """Free-form, but strings, lists and mappings only, and no scope key at any depth."""
    if isinstance(value, dict):
        for key, item in _mapping(where, value, None).items():
            _metadata(f"{where}.{key}", item)
    elif isinstance(value, list):
        for number, item in enumerate(value):
            _metadata(f"{where}[{number}]", item)
    else:
        _string(where, value)


def _check_rule(where: str, rule: Any) -> tuple[str, str]:
    """One rule against the schema; returns its id and severity."""
    _mapping(where, rule, _RULE)
    missing = [key for key in _REQUIRED if key not in rule]
    if missing:
        raise SecurityError(f"{where}: every rule needs id, languages, severity and message ({missing[0]} is missing)")
    rule_id, severity = _string(f"{where}.id", rule["id"]), _string(f"{where}.severity", rule["severity"])
    if not rule_id.startswith(ID_PREFIX):
        raise SecurityError(f"{where}: rule id {rule_id} does not start with {ID_PREFIX}")
    if _ID_SHAPE.fullmatch(rule_id) is None:
        raise SecurityError(f"{where}: rule id {rule_id!r} holds a character other than a-z, 0-9 and -")
    if severity not in SEVERITIES:
        raise SecurityError(f"{where}: severity {severity} is not one of {', '.join(SEVERITIES)}")
    _string(f"{where}.message", rule["message"])
    for number, language in enumerate(_items(f"{where}.languages", rule["languages"])):
        _string(f"{where}.languages[{number}]", language)
    _metadata(f"{where}.metadata", rule.get("metadata", {}))
    mode = rule.get("mode", "search")
    formulas, taint = sorted(rule.keys() & _FORMULA), sorted(rule.keys() & _TAINT)
    if mode == "search" and len(formulas) == 1 and not taint:
        _operand(f"{where}.{formulas[0]}", formulas[0], rule[formulas[0]])
    elif mode == "taint" and not formulas and {"pattern-sources", "pattern-sinks"} <= set(taint):
        for key in taint:
            for number, item in enumerate(_items(f"{where}.{key}", rule[key])):
                _operator(f"{where}.{key}[{number}]", item, _FORMULA)
    else:
        raise SecurityError(f"{where}: mode {mode!r} with {formulas + taint} is not a rule the guard accepts")
    return rule_id, severity


def _load(name: str, text: str) -> list[Any]:
    """The rules of one file: parsed strictly, checked as a tree."""
    _check_text(name, text)
    try:
        tree = yaml.load(text, Loader=_StrictLoader)  # noqa: S506 - _StrictLoader is a SafeLoader subclass
    except SecurityError as exc:  # raised by _StrictLoader, which does not know the file name
        raise SecurityError(f"{name}: {exc}") from exc
    except (yaml.YAMLError, RecursionError) as exc:
        raise SecurityError(f"{name}: not a YAML file the guard reads: {exc}") from exc
    if not isinstance(tree, dict) or set(tree) != {"rules"}:
        raise SecurityError(f"{name}: the top level must be exactly one key, rules")
    return _items(f"{name}: rules", tree["rules"])


def load_rules(rules: Path, samples: Path) -> Guarded:
    """Validate the rules directory: the ids and severities, sorted by id, and the canonical JSON of every rule in file
    order; every id needs `<id>.pos.py.txt` and `<id>.neg.py.txt` in `samples`."""
    found: dict[str, str] = {}
    checked: list[Any] = []
    for path in _rule_files(rules):
        try:
            text = path.read_bytes().decode("utf-8")
        except (OSError, UnicodeDecodeError) as exc:
            raise SecurityError(f"cannot read rule file {path}: {exc}") from exc
        for number, rule in enumerate(_load(path.name, text)):
            try:
                rule_id, severity = _check_rule(f"{path.name}: rules[{number}]", rule)
            except RecursionError as exc:
                raise SecurityError(f"{path.name}: rules[{number}] is nested too deeply") from exc
            if rule_id in found:
                raise SecurityError(f"a rule id is defined twice: {rule_id}")
            found[rule_id] = severity
            checked.append(rule)
    for rule_id in found:
        for kind in ("pos", "neg"):
            if not (samples / f"{rule_id}.{kind}.py.txt").is_file():
                raise SecurityError(f"rule {rule_id} has no {kind} sample in {samples}")
    return Guarded(dict(sorted(found.items())), json.dumps({"rules": checked}, sort_keys=True, ensure_ascii=True))


def check_rules(rules: Path, samples: Path) -> dict[str, str]:
    """`load_rules(...).severities`: `{rule id: severity}` sorted by id."""
    return load_rules(rules, samples).severities


def write_config(config: str, directory: Path) -> Path:
    """Write `config` to a new 0600 `rules.json` in a new 0700 subdirectory of `directory`; the only rule file that
    opengrep is given."""
    private = directory / "guarded-rules"
    try:
        private.mkdir(mode=0o700)
        private.chmod(0o700)
        path = private / "rules.json"
        handle = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW, 0o600)
        with os.fdopen(handle, "w", encoding="utf-8") as out:
            out.write(config)
    except OSError as exc:
        raise SecurityError(f"cannot write the canonical rules to {private}: {exc}") from exc
    return path
