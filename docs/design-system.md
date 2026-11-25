<!-- SPDX-License-Identifier: Apache-2.0 -->
# Design system: tokens, scales, theming and HUD limits

This page is the visual rule set of the phone app and the glasses HUD: one edge margin, one spacing rhythm, one corner
radius per theme, one stroke scale, and the hardware limits of the glasses display. Contributors apply it without
guessing; reviewers check changes against it ([AGENTS.md](../AGENTS.md), [ENGINEERING.md](../ENGINEERING.md) section 4).

## 0. Status: what exists today

- **Built:** `android/ui-tokens/tokens.json` is the only definition of colours and sizes in our code, and
  `tools/codegen/gen_tokens.py` generates the Kotlin constants of the `:ui-tokens` module from it; `make check-codegen`
  fails on a stale or hand-edited file ([module README](../android/ui-tokens/README.md)). The file holds
  **placeholder values** (`$status` is `"placeholder"`, generated as `TOKENS_STATUS`) in these top-level groups:
  `hud`, `color`, `type`, `size`, `space`, `companion`, `shape`, `stroke`, `opacity`, `motion`, `font_scale`,
  `elevation`, `theme` (the built-in light theme), `safe_palette`, `semantic` (aliases such as `semantic.color.surface`
  -> `theme.color.surface`), `component` and `icon_set`; the generator also emits the `ThemeTokens` class (one property
  per themeable token). The enrolment screen reads `Space.Phone.M_DP` for its padding.
- **Row status:** the `in file` marks in the tables below were set against the first, smaller token file; the file has
  grown since and the marks have not been re-checked against it, so a value without the mark may already be in
  `tokens.json`. The file is the source of truth.
- **Not built:** a HUD renderer of our own. The glasses values in section 4 are the display limits.

## 1. Principles

1. **One value per role.** A spacing, radius or stroke comes from a short list in a token; UI code never contains a
   literal `dp`, `sp`, pixel, colour or font value (a lint that enforces this is planned).
2. **A grid.** Phone: a 4 dp grid with an 8 dp rhythm. Glasses: a 4 px layout grid and a 2 px dot grid (our dot-matrix
   glyphs are drawn in 2 px cells); text-box heights follow the hardware formula and are the only off-grid values.
3. **One edge margin, one radius, one hairline.** Everything at the screen edge uses the same inset; every container
   and standalone control uses the theme's radius (one step smaller when nested); every divider is the same hairline.
4. **Proximity.** The gap between groups is larger than the gap inside a group (phone 8 inside, 16 between, 24 between
   sections; glasses 4 inside a box, 8 between tiles).
5. **Phone first for touch, glasses first for hardware.** A phone control is at least 48 dp and survives a 200 % font
   scale (minimum heights, never fixed ones). A glasses value is first checked against the limits of section 4.1.
6. **Colour is never the only signal.** A state that colour carries also gets a word, an icon or a shape. Contrast
   floors: text 4.5:1; large text and non-text parts (outlines, icons, focus ring) 3:1 (WCAG 2.x AA).
7. **Component-library defaults are overridden only where this page says so** (the phone follows Material 3 guidance
   otherwise).

## 2. Token layers

`tokens.json` carries the three layers: primitives (`space.phone.m` = 16), the `semantic` group of aliases and the
`component` group. Whether the generator enforces every rule below is not re-checked on this page (section 0):

| Layer | What it is | Example | Who reads it |
|---|---|---|---|
| 1. Primitive | a raw value: a scale step, a hex colour, a font id; no meaning | `space.phone.m` = 16 dp, `shape.phone.m` = 12 dp | the generator and theme files only |
| 2. Semantic | a role, as an alias of a primitive or of the active theme's value | `space.card` -> `space.phone.m`; `radius.control` -> the theme radius; `color.surface` | all UI code |
| 3. Component | a value only one component has | `component.button.height` -> `size.phone.button_h` = 48 | that one component |

Rules of the design: UI code reads layers 2 and 3, never layer 1; an alias points one layer down, never sideways or
in a loop, and the generator will reject a dangling or cyclic alias; a theme supplies only layer-2 colour roles, one
radius step and a font-family id, and layers 1 and 3 stay global. Generated names keep the unit as a suffix, as the
current generator does (`space.phone.m` is `Space.Phone.M_DP`).

## 3. Phone scales (dp; text in sp)

### 3.1 Spacing steps (`space.phone.*`)

| Step | dp | Use | Status |
|---|---|---|---|
| `xs` | 4 | icon to its label, two lines of one text block, inside a badge | planned |
| `s` | 8 | inside a group: between chips, buttons side by side, icon to text in a button | planned |
| `sm` | 12 | chip side padding, vertical padding of a two-line row | planned |
| `m` | 16 | the base step: screen edge inset, card padding, row side padding, gap between groups | in file (placeholder 16) |
| `l` | 24 | dialog and sheet padding, gap between sections, button side padding | planned |
| `xl` | 32 | top of a hero block, gap before the first section of an empty state | planned |
| `xxl` | 48 | empty-state icon block | planned |

### 3.2 Edge inset (`space.phone.margin`, planned)

16 dp left and right on a compact-width phone (below 600 dp) for everything that touches the edge: screens, cards,
banners, dialogs, snackbars, the floating button; 24 dp on medium and expanded widths (not a target in the first
build). The app draws edge to edge: every screen consumes the window insets (status bar, navigation bar, cutout,
keyboard) and adds the margin on top; content is never padded by a hard-coded bar height. A dialog is the screen width
minus 2 x 16, between 280 and 560 dp. Only full-bleed pictures, edge-to-edge dividers and the scrim ignore the margin.

### 3.3 Padding and heights by component (planned)

| Component | Values (dp) |
|---|---|
| Screen content | 16 left and right; 16 below the top bar; 24 above the bottom bar; sections 24 apart |
| Button | min height 48; side padding 24 (16 with a leading icon); icon 24, gap 8; two buttons 8 apart |
| Card | padding 16; text lines 4 apart; text to action row 8; cards 8 apart; outline, no shadow; never nested |
| List row | min height 56 (one line) / 72 (two lines); side padding 16; leading icon 24, 16 to the text; divider inset 16 |
| Section header | 24 above, 8 below, 16 from the start |
| Chip | height 32 inside a 48 hit area; side padding 12; icon 16, gap 8; chips 8 apart |
| Switch row | a list row whose whole surface toggles; switch 52 x 32 at the end, 16 from the edge |
| Text field | min height 56; side padding 16; supporting text 4 below, 16 from the start |
| Dialog | outer margin 16; padding 24; title to body 16; body to actions 24; actions end-aligned, 8 apart |
| Bottom sheet | padding 24 at the sides, 16 below the handle; handle 32 x 4 |
| Top bar / bottom bar | height 64 each; icon buttons 48 with 4 around them, so a 24 dp glyph sits 16 from the edge; bottom-bar labels always shown |

Heights that hold text are minimums, so a 200 % font scale never clips an action.

### 3.4 Corner radius (planned)

A theme sets **one** number, the container step: 0, 4, 8, 12 or 16 dp (default 12; capped at the 16 dp padding so a
corner never clips content).

| Role | Default | Used by |
|---|---|---|
| `radius.container` | 12 | card, banner, frame, menu, snackbar, selection highlight |
| `radius.overlay` | = container | dialog, bottom sheet (top corners); its own name so it can change as data |
| `radius.control` | = container | button, chip, text field, navigation indicator standing directly on the screen |
| `radius.nested` | one step below the container (8) | a control inside a container: a button in a card or dialog |
| none | 0 | full-bleed images, dividers, the scrim |
| round by nature | circle or pill | switch, slider, radio, progress ends, avatar, badges |

The nested step is derived, not chosen: 16 gives 12, 12 gives 8, 8 gives 4, 4 and 0 give 0. This overrides the
mixed Material 3 component defaults (dialog 28, chip 8, text field 4, fully rounded buttons) with one style per theme.

### 3.5 Strokes, elevation, sizes, type (planned unless marked)

| Group | Values |
|---|---|
| Stroke (`stroke.phone.*`) | `hairline` 1 (dividers, outlines), `medium` 2 (focus, selected, error, icon weight), `thick` 4 (progress, critical bar) |
| Elevation (`elevation.phone.*`) | `flat` 0 (default; surfaces are separated by colour and the hairline), `sheet` 1, `raised` 3 (menu, bars while content scrolls under them), `overlay` 6 (dialog); global, not themeable |
| Touch target | at least 48 x 48, at least 8 between neighbours |
| Icons | 16 inline and in chips, 24 standard, 48 empty state |
| Type (sp / line height) | caption 12 / 16, label 14 / 20, body 16 / 24 (in file: 16), title 22 / 28 (in file: 22), mono 14 / 20 |

Fonts, weights and the palette are not decided yet; the colours in the token file are greys without hue.

## 4. Glasses HUD (G2: 576 x 288, one image for both eyes)

### 4.1 What the display can and cannot do

Source of each line: `hardware` = a fact of the display or its firmware from documentation and driver code (not
measured by us unless stated); `ours` = a choice of this project, which can change.

| Limit | Source | Consequence |
|---|---|---|
| Firmware text: one font, one size, line pitch 27 px, left and top aligned, no bold, no inverse, no grey | hardware | text size is no design choice; centring is a box position |
| Text box height = 27 x lines + 8, at least 40 px, at most 8 lines, 4 px padding | hardware (in file: `hud.text.lines` 8, `line_pitch` 27) | box heights are formula values: 3 lines = 89, 8 lines = 224 |
| At most 6 text boxes per page; no fill or background; a rounded box only with a border, border 0-5 px, radius 0-10 px | hardware | the first build draws no frames |
| At most 4 image containers, each 20-200 x 20-100 px, 16 grey levels (4-bit), no partial update; images draw over text | hardware (upload times measured on our glasses) | rounded shapes exist only as drawn pixels in an image |
| No image upload while the microphone streams | ours | glasses art changes wait for the end of a voice command |
| A structural change rebuilds the page: at least 300 ms blank, microphone stopped | hardware | spacing and layout change only when a page is declared, never live |
| The visible area at the edges | not measured yet | the margins below are assumptions kept as data |
| How many of the 16 grey levels are distinguishable | not measured yet | strokes and dots use the brightest level; dim levels only inside images |

### 4.2 Safe area, grid and spacing

| Item | Value | Status |
|---|---|---|
| Canvas | 576 x 288 px | in file (`hud.canvas`) |
| Safe area | x 32..544, y 24..264 (side margin 32, top and bottom 24) | in file (`space.hud.margin`); an assumption until measured on glass |
| Layout grid | 4 px for box positions and widths; 2 px dot grid inside images | planned |
| Spacing steps (`space.hud.*`) | 2, 4 (text-box pad), 8 (gap between image tiles), 16, 24, 32 | in file: `s` 4, `m` 8; the rest planned |
| Gap between the face area, the indicator column and the text card | 4 px | planned |
| Text inside a box | 4 px from each edge (hardware pad) | hardware |

No box, image or text touches the canvas edge or crosses the safe rectangle. Box positions will live in layout data,
not in tokens: tokens hold only side-free values (strokes, radii, greys, glyph sizes, margins, gaps).

### 4.3 Glyphs, strokes, greys

| Item | Value | Status |
|---|---|---|
| Large digits (our dot-matrix set) | 5 x 7 cells, round dots of 8 px on a 10 px pitch; a digit is 48 x 68 px | specified; the file still holds the older estimate `type.hud.clock` 56 |
| Small glyphs | 5 x 7 cells, square 2 x 2 px dots; capitals 14 px (18 with descenders), advance 12 px | specified; the file holds 13 |
| Icons | drawn on the 2 px grid, 14-30 px wide | specified; `size.hud.icon` 24 is in file |
| Firmware text width | about 9.2 px per Latin character for budgets: 34 characters per line in a 324 px card, 54 at full width | specified |
| Strokes | 2 px rules, dividers and icon strokes; 4 px for a critical frame; never 1 px; 0 = no frame (first build) | planned |
| Corner radius of an outlined box | 8 px (inside the hardware range 0-10); unused while no frame is drawn | planned |
| Greys | 16 levels, value = level x 17; firmware text is always full green | hardware; `color.hud.dim` in file is a placeholder |

## 5. Component recipes (planned)

- **Button:** min height 48, side padding 24 (16 with icon), radius `radius.control` (`radius.nested` inside a card,
  dialog or sheet). Primary: filled with `accent`; secondary: hairline outline. A destructive action uses the critical
  colour plus a word and is never preselected.
- **Card:** `surface_variant`, radius `radius.container`, hairline outline, no shadow, padding 16. A tappable card is
  at least 48 high and shows a pressed state.
- **Dialog:** screen width minus 2 x 16 (at most 560), radius `radius.overlay`, padding 24, elevation `overlay`.
- **List row:** min 56 / 72, side padding 16, content left edge on the 16 dp margin line, so rows, cards and headers align.
- **Chip:** 32 high in a 48 hit area, radius `radius.control`; selected = filled plus a check icon (shape, not only colour).
- **Text field:** outlined, filled with `surface`, min 56, hairline; focused 2 dp in `accent`; error 2 dp in the
  critical colour plus an icon and a message. The chat composer is calmer (I-118): 1 dp `composer_outline` at rest,
  1 dp `muted` focused (a running dictation keeps the 2 dp `accent` edge), its icons (mic, attach, expand, Send) in
  `composer_icon`; every other field is unchanged.
- **Glasses talk band:** a borderless 3-line text box (89 px) at the bottom of the text card; live words at most three
  updates per second; error lines hold 2 s, then the band is blank.
- **Glasses text card:** a 324 px wide text box, at most 8 lines, no border in the first build; longer titles are cut
  with `…`; writes on a list change are coalesced.

## 6. Theming model (planned)

No theme engine exists yet. The design: screens never know a colour, radius or font; they ask a named role and the
active theme answers, so switching a theme is a data change without a restart.

| Token group | May a theme override it? |
|---|---|
| Colour roles (`surface`, `surface_variant`, `on_surface`, `muted`, `outline`, `accent`, `on_accent`, `icon_tint`, background) | yes |
| Corner radius: one container step (0, 4, 8, 12, 16) | yes; nested and overlay radii follow from it |
| Font family | the mechanism yes; one allowed value (`system`) in the first build |
| Type scale, spacing and density, sizes, strokes, elevation, motion | no: they move edges and widths or break the 48 dp and font-scale rules |
| Contrast floors | no: the validator owns them |
| Reserved security roles | never |

**Which theme is active**, in priority order: (1) the user's manual pick, which always wins; (2) a time-of-day rule
(later); (3) the system light/dark setting, through a built-in light and dark theme; (4) context rules (later); (5) a
built-in default. The agent, a voice command, a notification action, the server or any protocol frame can never set
or change the theme; only the app's appearance settings write it. An automatic change waits while a confirmation or
approval screen is open; a manual pick applies at once. The last theme is restored before the first frame, so the app
never flashes the default.

**Validation and fallback:** a theme is rejected, never auto-fixed, when a role is missing, a key is unknown, a value
has the wrong type, a text pair is below 4.5:1, an outline or icon pair is below 3:1, or it names a reserved role.
The fallback chain is the last valid theme, then the built-in for the current system mode, then the built-in default.

**Security cues a theme can never hide:** approval and confirmation screens, the enrolment fingerprint comparison,
revoke and emergency screens, banners for a revoked or lapsed device and for link errors, the listening cue and the
link state are drawn from reserved roles that a theme file has no key for. They sit on their own opaque surface with a
fixed radius (12 dp), a fixed 2 dp border, an icon shape and a word, in a light and a dark variant checked against the
contrast floors at build time.

**Glasses side:** a glasses theme is not colour. It is a watch face, a glyph set and a grey ramp that maps the same
role names to the 16 levels, with minimum levels (placeholders, not yet checked on glass). Firmware text, every text
box (so the listening line, approval cards and error text), the safe area and the box limits cannot be themed. A face
change rebuilds the page (section 4.1), so it happens only on the user's pick, never during a voice command or while
an approval card is up.

**Theme files from the user (later):** data only (colours, one radius step, ids from our own lists), picked through
the phone's file picker by an explicit action and run through the same validator; no code, scripts, URLs or fonts.
Until that lands with its own security review, the app ships built-in themes only.

## 7. Checklist for a UI change

1. Every spacing, size, radius, stroke and colour comes from a token constant (`Space.Phone.M_DP`, not `16`); the
   conversion to platform units happens in one adapter file.
2. Edge inset is the margin; window insets are consumed, not guessed; interactive elements are at least 48 dp.
3. Radii only through the radius roles; round shapes only for the parts listed as round by nature.
4. A state that colour carries also has a word or a shape; user-visible text is a string resource.
5. The change was looked at with a 200 % font scale.
6. A glasses change keeps to the safe area, the text-box formula and the box limits (at most 4 images, 6 text boxes).
7. A new token gets its row on this page in the same change.
