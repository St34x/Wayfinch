# SPDX-License-Identifier: Apache-2.0
"""Token layers for gen_tokens.py (T1.368a): resolve the `semantic` and `component` aliases of tokens.json.

tokens.json holds primitive groups (raw values) plus four sections read here and removed from the primitive tree:
- `theme`: the built-in light theme, the defaults of ThemeTokens; a leaf is a `value` or an `alias` to a primitive;
- `safe_palette`: the fixed light and dark value of every reserved security role (`critical: {light, dark}`);
- `semantic`: roles; a leaf has an `alias` (dotted path, one level down: primitive, `theme.*` or another semantic
  token), `themeable`, optional `reserved`, `allowed`, `note`; `scale_step_below(<path>)` derives the nested radius;
- `component`: tokens of one component; a leaf aliases a semantic or a primitive token.
`expand` returns the plain tree for the constant renderer (every resolved token injected as `{value, unit, note}` at its
own path, so `semantic.space.card` becomes `Space.CARD_DP` and `component.button.height` `Component.Button.HEIGHT_DP`;
reserved roles become `Reserved.<Group>.<NAME>_LIGHT` / `_DARK`) and the ThemeTokens fields: one per leaf of the
semantic or component layer with `themeable: true` (colour, space, size, radius, stroke, type, elevation, opacity,
motion, icon set), named after its key path with the unit as suffix (a colour role keeps its bare name;
`radius.container` is `radiusDp`), the token's value as default. `allowed` bounds a leaf: a list of values, `{min, max}`
or `colour`. A token
under `semantic.hud` or `semantic.reserved`, a leaf flagged `reserved`, and `FIXED_TOKENS` (touch-target floor, safe
radius and stroke) are fixed in every theme: `themeable: true` on one is an error and it gets no field. `check_complete`
is the strict rule of the real file. Any fault raises CodegenError starting with the key path in tokens.json.
"""

import copy
import re
from collections.abc import Iterator
from typing import Any, NoReturn

from protocol_model import CodegenError

OWN_SECTIONS = ("semantic", "component", "theme", "safe_palette")
Keys = tuple[str, ...]
Node = dict[str, Any]
Field = tuple[str, Any, str | None]  # (ThemeTokens property name, default value, unit)

_MAY_POINT_AT = {
    "semantic": ("primitive", "theme", "semantic"),
    "component": ("primitive", "semantic"),
    "theme": ("primitive",),
}
_LEAF_KEYS = ("alias", "value", "themeable", "reserved", "allowed", "note")
_STEP = re.compile(r"scale_step_below\((.+)\)")
_MODE = re.compile(r"([a-z_.]+)\[mode\]")
_STEP_BELOW = {16: 12, 12: 8, 8: 4, 4: 0, 0: 0}
_FIELD_NAMES: dict[Keys, str] = {("radius", "container"): "radius", ("type", "family"): "type_family"}
_CLIP = 60
_COLOUR = re.compile(r"#(?:[0-9A-Fa-f]{6}|[0-9A-Fa-f]{8})")
_RESERVED_GROUP = ("semantic", "reserved")
_FIXED_GROUPS = (("semantic", "hud"), _RESERVED_GROUP)  # no theme names a HUD or a safe-surface token
# the phone tokens no theme changes: the 48 dp touch-target floor and the corner and outline of a safe surface
FIXED_TOKENS = (("semantic", "size", "touch_min"), ("semantic", "radius", "safe"), ("semantic", "stroke", "safe"))


def _fail(path: Keys, message: str) -> NoReturn:
    raise CodegenError(f"{'.'.join(path)[:80]}: {message}")


def _get(tree: object, keys: Keys) -> Node | None:
    for key in keys:
        tree = tree.get(key) if isinstance(tree, dict) else None
    return tree if isinstance(tree, dict) and ("alias" in tree or "value" in tree) else None


def _leaves(path: Keys, group: object) -> Iterator[tuple[Keys, Node]]:
    if not isinstance(group, dict):
        _fail(path, "must be an object")
    for key in sorted(k for k in group if not k.startswith("$")):
        child = group[key]
        if not isinstance(child, dict):
            _fail((*path, key), "must be an object")
        if "alias" in child or "value" in child:
            yield (*path, key), child
        else:
            yield from _leaves((*path, key), child)


def _check_primitives(path: Keys, group: Node) -> None:
    for key, child in group.items():
        if isinstance(child, dict) and "alias" in child:
            _fail((*path, key), "a primitive token holds a value, not an alias")
        if isinstance(child, dict):
            _check_primitives((*path, key), child)


class _Resolver:
    def __init__(self, data: Node, primitives: Node) -> None:
        self.data = data
        self.primitives = primitives

    def lookup(self, name: str) -> tuple[str, Keys, Node] | None:
        """(layer, path, leaf) of the token a dotted alias names."""
        keys = tuple(name.split("."))
        semantic, theme, component = self.data.get("semantic"), self.data.get("theme"), self.data.get("component")
        candidates = [
            ("semantic", ("semantic", *keys), _get(semantic, keys) or _get(semantic, ("reserved", *keys))),
            ("primitive", keys, _get(self.primitives, keys)),
        ]
        if keys[0] == "theme":
            candidates.append(("theme", keys, _get(theme, keys[1:])))
        if keys[0] == "component":
            candidates.append(("component", keys, _get(component, keys[1:])))
        return next(((layer, path, node) for layer, path, node in candidates if node), None)

    def resolve(self, path: Keys, node: Node, layer: str, trail: tuple[Keys, ...] = ()) -> tuple[Any, str | None]:
        """(value, unit) of a token; `trail` holds the tokens being resolved, trail[0] is where a fault is reported."""
        where = trail[0] if trail else path
        alias = node.get("alias")
        if not isinstance(alias, str):
            _fail(where, "must be an alias to a token one layer down, not a value")
        step = _STEP.fullmatch(alias)
        name = step.group(1) if step else alias
        found = self.lookup(name)
        if found is None:
            _fail(where, f"dangling alias {name[:_CLIP]!r}")
        target_layer, target_path, target = found
        if target_layer not in _MAY_POINT_AT[layer]:
            allowed = ", ".join(_MAY_POINT_AT[layer])
            _fail(
                where,
                f"alias {name[:_CLIP]!r} points at the {target_layer} layer; a {layer} token may point at {allowed}",
            )
        if target_path == path or target_path in trail:
            _fail(where, f"alias cycle through {name[:_CLIP]!r}")
        if "value" in target:
            value, unit = target["value"], target.get("unit")
        else:
            value, unit = self.resolve(target_path, target, target_layer, (*trail, path))
        if step and value not in _STEP_BELOW:
            _fail(where, f"{value!r} is not a radius step (0, 4, 8, 12, 16)")
        return (_STEP_BELOW[value] if step else value), unit

    def reserved(self, path: Keys, node: Node, trail: tuple[Keys, ...] = ()) -> tuple[str, str]:
        """(light, dark) colour of a reserved role: an entry of safe_palette (`x[mode]`) or another reserved role."""
        alias = str(node.get("alias"))
        mode = _MODE.fullmatch(alias)
        if mode:
            entry = self.data.get("safe_palette", {}).get(mode.group(1).replace(".", "_"))
            if not isinstance(entry, dict) or not {"light", "dark"} <= entry.keys():
                _fail(path, f"dangling alias {alias[:_CLIP]!r} (safe_palette needs light and dark)")
            return entry["light"], entry["dark"]
        target_path = ("semantic", "reserved", *alias.split("."))
        target = _get(self.data, target_path)
        if target is None:
            _fail(path, f"dangling alias {alias[:_CLIP]!r}")
        if target_path == path or target_path in trail:
            _fail(trail[0] if trail else path, f"alias cycle through {alias[:_CLIP]!r}")
        return self.reserved(target_path, target, (*trail, path))


def _put(tree: Node, at: Keys, token: Node, where: Keys) -> None:
    node = tree
    for key in at[:-1]:
        node = node.setdefault(key, {})
        if "value" in node:
            _fail(where, "collides with a primitive token")
    if at[-1] in node:
        _fail(where, "collides with a primitive token or another role of the same name")
    node[at[-1]] = token


def _camel(name: str) -> str:
    head, *rest = name.split("_")
    return head + "".join(part.title() for part in rest)


def _fixed(path: Keys, leaf: Node) -> str | None:
    """Why a token is fixed in every theme (`reserved` or `fixed`), None when a theme may override it."""
    if leaf.get("reserved") is True or path[:2] == _RESERVED_GROUP:
        return "reserved"
    return "fixed" if path[:2] in _FIXED_GROUPS or path in FIXED_TOKENS else None


def _check_themeable(path: Keys, leaf: Node) -> bool:
    """Whether the leaf is themeable; a fixed token is never, a flag that is not a boolean is refused."""
    flag = leaf.get("themeable")
    if flag is not None and not isinstance(flag, bool):
        _fail((*path, "themeable"), "must be true or false")
    kind = _fixed(path, leaf)
    if flag and kind:
        _fail(path, f"a {kind} token cannot be themeable: it has no ThemeTokens field")
    return bool(flag)


def _check_bound(path: Keys, leaf: Node, value: Any) -> None:
    """The `allowed` bound of a leaf: a list of values, a {min, max} range of integers, or the word `colour`."""
    if "allowed" not in leaf:
        return
    allowed = leaf["allowed"]
    where = (*path, "allowed")
    if isinstance(allowed, list):
        if value not in allowed:
            _fail(path, f"{value!r} is not one of the allowed values {allowed}")
    elif allowed == "colour":
        if not (isinstance(value, str) and _COLOUR.fullmatch(value)):
            _fail(path, f"{str(value)[:_CLIP]!r} is not an allowed colour (#RRGGBB or #AARRGGBB)")
    elif isinstance(allowed, dict) and set(allowed) == {"min", "max"}:
        low, high = allowed["min"], allowed["max"]
        if not all(isinstance(n, int) and not isinstance(n, bool) for n in (low, high)) or low > high:
            _fail(where, "a range holds two integers, min not above max")
        if isinstance(value, bool) or not isinstance(value, int) or not low <= value <= high:
            _fail(path, f"{str(value)[:_CLIP]!r} is outside the allowed range {low}..{high}")
    else:
        _fail(where, 'must be a list of values, a {"min", "max"} range or "colour"')


def _theme_field(layer: str, path: Keys, value: Any, unit: str | None) -> Field:
    """The ThemeTokens field of a themeable token: a colour role keeps its bare name, every other leaf its key path."""
    parts = path[1:] if layer == "semantic" else path
    if layer == "semantic" and path[1] == "color":
        if not (isinstance(value, str) and value.startswith("#")):
            _fail(path, "a themeable colour must resolve to a colour")
        key = path[2]
    else:
        key = _FIELD_NAMES.get(parts) or "_".join(parts)
    return _camel(key + (f"_{unit}" if unit and isinstance(value, int) else "")), value, unit


def _token(leaf: Node, value: Any, unit: str | None) -> Node:
    return {"value": value, **({"unit": unit} if unit else {}), **({"note": leaf["note"]} if "note" in leaf else {})}


def _layer(resolver: _Resolver, tree: Node, layer: str, fields: list[Field]) -> None:
    for path, leaf in _leaves((layer,), resolver.data.get(layer, {})):
        for extra in sorted(k for k in leaf if k not in _LEAF_KEYS):
            _fail(
                (*path, extra), "a semantic or component token holds only alias, themeable, reserved, allowed and note"
            )
        themeable = _check_themeable(path, leaf)
        if path[:2] == _RESERVED_GROUP:
            for mode, colour in zip(("light", "dark"), resolver.reserved(path, leaf), strict=True):
                _put(tree, ("reserved", *path[2:-1], f"{path[-1]}_{mode}"), {"value": colour}, path)
            continue
        value, unit = resolver.resolve(path, leaf, layer)
        if isinstance(leaf.get("allowed"), list):  # a range or colour bound is checked by check_bounds, after rendering
            _check_bound(path, leaf, value)
        if themeable:
            field = _theme_field(layer, path, value, unit)
            if any(field[0] == taken[0] for taken in fields):
                _fail(path, f"the ThemeTokens field {field[0]} is already taken by another token")
            fields.append(field)
        if not (themeable and layer == "semantic" and path[1] == "color"):  # a themeable colour is a field only
            _put(tree, path[1:] if layer == "semantic" else path, _token(leaf, value, unit), path)


def expand(data: Node) -> tuple[Node, list[Field]]:
    """The primitive tree with every semantic, component and reserved token injected, and the ThemeTokens fields."""
    primitives = {k: v for k, v in data.items() if k not in OWN_SECTIONS}
    for key in sorted(k for k in primitives if isinstance(primitives[k], dict)):
        _check_primitives((key,), primitives[key])
    resolver = _Resolver(data, primitives)
    tree = copy.deepcopy(primitives)
    fields: list[Field] = []
    for layer in ("semantic", "component"):
        _layer(resolver, tree, layer, fields)
    return tree, fields


def check_bounds(data: Node) -> None:
    """Every `allowed` bound holds for the resolved value of its leaf.

    Run after the constants are rendered, so a malformed value is reported as malformed before it is out of range.
    """
    primitives = {k: v for k, v in data.items() if k not in OWN_SECTIONS}
    resolver = _Resolver(data, primitives)
    for layer in ("semantic", "component"):
        for path, leaf in _leaves((layer,), data.get(layer, {})):
            if "allowed" in leaf and path[:2] != _RESERVED_GROUP:
                _check_bound(path, leaf, resolver.resolve(path, leaf, layer)[0])


def _incomplete(path: Keys, leaf: Node) -> str | None:
    if _fixed(path, leaf):
        return "a fixed token carries no themeable key" if "themeable" in leaf else None
    if "themeable" not in leaf:
        return "a phone token must carry themeable and, when it is themeable, an allowed bound"
    return "a themeable token needs an allowed bound" if leaf["themeable"] is True and "allowed" not in leaf else None


def check_complete(data: Node) -> None:
    """The strict rule of the real tokens.json (gen_tokens `main` only): the schema is closed over every phone token.

    A leaf of the semantic or component layer carries `themeable`; a themeable one carries an `allowed` bound; a fixed
    one (HUD, reserved, `FIXED_TOKENS`) carries no `themeable` key at all.
    """
    for layer in ("semantic", "component"):
        for path, leaf in _leaves((layer,), data.get(layer, {})):
            problem = _incomplete(path, leaf)
            if problem:
                _fail(path, problem)
