<!-- SPDX-License-Identifier: Apache-2.0 -->
# android/hud

## Purpose
The pure text core of the glasses HUD (576x288, one firmware font): text fit (`text/`) and the HUD string catalog
(`i18n/`). No Android, I/O or clock. There is no image dashboard here any more (T1.451, operator 2026-11-14): the
dot-matrix tiles, Home layouts, display controller, compositor, glance hub and Home declaration/updates were removed;
the vendor firmware dashboard is the only idle screen on the glasses (git history keeps the old code).

## Public API
- `text/GlyphWidths`: px width table (`of(codePoint)`, null = not in the table), `EMPTY_LINE`, `ELLIPSIS`, `MAX_PX` (20);
  `text/sanitize(text)`: NFC, breaks as `\n`, controls, bidi, zero-width characters and emoji removed, quotes and dashes
  to ASCII, other characters outside the table `?`; `textWidth`, `fit(text, widthPx)` (one row, cut with `…`),
  `wrap(text, widthPx, lines)` (last row ends `…` if cut). Widths are rounded up, S34 pending (KDoc).
- `i18n/HudCatalog.load(language)`: the HUD strings with plural rules and a fallback chain (`HudParity` checks the
  catalogs against each other).

## Invariants
- `fit`/`wrap` rows are never wider than `widthPx` or empty; a `widthPx` below `MAX_PX` or `lines` below 1 throws.
  Agent text goes through `sanitize` first: the firmware drops a glyph it lacks silently.
