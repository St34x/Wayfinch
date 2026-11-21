# SPDX-License-Identifier: Apache-2.0
"""Shared fixtures of the no-literal gate tests (T1.368b): one planted violation and one control per rule."""

ROLES = ("safe.surface", "safe.on_surface", "safe.outline", "status.critical", "status.on_critical", "status.warning",
         "status.ok", "cue.listening", "cue.link_ok", "cue.link_wait", "cue.link_off")  # fmt: skip
KT = "android/shell/src/main/kotlin/app/hudcompanion/shell/Screen.kt"
VALUES_XML = "android/app/src/main/res/values/dimens.xml"
LAYOUT_XML = "android/app/src/main/res/layout/main.xml"
SHELL_PKG = "android/shell/src/main/kotlin/app/hudcompanion/shell/"
KIT_KT = SHELL_PKG + "kit/Thing.kt"
UITOKENS_PKG = "android/ui-tokens/src/main/kotlin/app/hudcompanion/uitokens/"
APP_MAIN = "android/app/src/main/kotlin/app/hudcompanion/"
APP_DEBUG = "android/app/src/debug/kotlin/app/hudcompanion/debug/"
GEN = "import app.hudcompanion.uitokens.generated."
TOUCH_FLOOR = f"{GEN}Size\nval a = Size.TOUCH_MIN_DP\nval b = Size.Phone.TOUCH_MIN_DP\n"
_WIDGETS: tuple[str, ...] = ("TextView", "Button", "ImageButton", "Switch", "EditText", "ImageView")
_WIDGETS += ("ProgressBar", "SeekBar", "CheckBox", "RadioButton", "GradientDrawable", "PopupMenu")
_GROUP_READS = [  # (token group, a member of it): every themeable group is read directly once
    ("Space", "Phone.S_DP"), ("Type", "Phone.BODY_SP"), ("Size", "Phone.ICON_DP"), ("Stroke", "Phone.HAIRLINE_DP"),
    ("Shape", "Phone.X_DP"), ("Opacity", "Phone.DISABLED_PERCENT"), ("Motion", "Phone.SNACKBAR_MS"),
    ("FontScale", "Phone.MAX_PERCENT"), ("Elevation", "Phone.RAISED_DP"), ("Component", "Card.RADIUS_DP"),
    ("Radius", "CONTAINER_DP"), ("Space", "TEXT_GAP_DP"), ("Color", "Phone.ACCENT"),
]  # fmt: skip
GLASSES_KT = "android/glasses/src/main/kotlin/app/x/Link.kt"
VIEW_NEGATIVES = [
    ("view-px", KT, "val p = style.px(16)\n", "view-literal"),
    ("view-sp-px", KT, "val p = style.spPx(14)\n", "view-literal"),
    ("view-px-arithmetic", KT, "val p = style.px(Space.Phone.S_DP * 2)\n", "view-literal"),
    ("view-set-padding", KT, "view.setPadding(8, 0, 0, 0)\n", "view-literal"),
    ("view-set-padding-relative", KT, "view.setPaddingRelative(pad, 4, pad, pad)\n", "view-literal"),
    ("view-set-text-size", KT, "text.setTextSize(14f)\n", "view-literal"),
    ("view-text-size-property", KT, "paint.textSize = 14f\n", "view-literal"),
    ("view-corner-radius", KT, "drawable.cornerRadius = 8f\n", "view-literal"),
    ("view-set-corner-radius", KT, "drawable.setCornerRadius(8f)\n", "view-literal"),
    ("view-set-stroke", KT, "drawable.setStroke(2, colour)\n", "view-literal"),
    ("view-layout-params", KT, "val l = LinearLayout.LayoutParams(MATCH, 48)\n", "view-literal"),
    ("view-margin-layout-params", KT, "val l = ViewGroup.MarginLayoutParams(48, WRAP)\n", "view-literal"),
    ("view-elevation", KT, "card.elevation = 4f\n", "view-literal"),
    ("view-set-elevation", KT, "card.setElevation(4f)\n", "view-literal"),
    ("view-set-duration", KT, "anim.setDuration(200)\n", "view-literal"),
    ("view-duration", KT, "anim.duration = 200L\n", "view-literal"),
    ("view-typeface", KT, "val f = Typeface.create(base, 500, false)\n", "view-literal"),
    ("view-const-dp", KT, "const val GAP_DP = 16\n", "view-literal"),
    ("view-const-sp-typed", KT, "private const val BODY_SP: Int = 14\n", "view-literal"),
    ("view-const-px", KT, "const val EDGE_PX = 3\n", "view-literal"),
    ("view-const-ms", KT, "const val HIDE_MS = 24 * 60 * 60 * 1_000L\n", "view-literal"),
    ("view-in-debug-source", APP_DEBUG + "Screen.kt", "val p = style.px(16)\n", "view-literal"),
    (
        "view-in-a-file-importing-views",
        APP_MAIN + "overlay/Pop.kt",
        "import android.view.View\nval p = style.px(16)\n",
        "view-literal",
    ),
    ("colour-hex-int", KT, "val c = 0xFF112233.toInt()\n", "colour-int"),
    ("colour-hex-long", KT, "val c = 0x80112233L\n", "colour-int"),
    ("colour-hex-underscores", KT, "val c = 0xFF_11_22_33\n", "colour-int"),
    ("colour-parse", KT, "val c = Color.parseColor(hex)\n", "colour-int"),
    ("colour-rgb-variables", KT, "val c = Color.rgb(r, g, b)\n", "colour-int"),
    ("colour-argb-variables", KT, "val c = Color.argb(a, r, g, b)\n", "colour-int"),
    *[(f"kit-{name.lower()}", KT, f"val v = {name}(context)\n", "kit-boundary") for name in _WIDGETS],
    ("kit-alert-dialog", KT, "val b = AlertDialog.Builder(context)\n", "kit-boundary"),
    ("kit-toast", KT, "Toast.makeText(context, text, 0).show()\n", "kit-boundary"),
    ("kit-qualified-widget", KT, "val v = android.widget.TextView(context)\n", "kit-boundary"),
    ("kit-material3", KT, "import androidx.compose.material3.Text\n", "kit-boundary"),
    ("kit-color-phone", KT, f"{GEN}Color\nval c = Color.Phone.ACCENT\n", "kit-boundary"),
    ("kit-color-phone-dark", KT, f"{GEN}Color\nval c = Color.PhoneDark.ACCENT\n", "kit-boundary"),
    ("kit-color-phone-alias", KT, f"{GEN}Color as TokenColour\nval c = TokenColour.Phone.ACCENT\n", "kit-boundary"),
    ("kit-color-phone-object", KT, f"{GEN}Color.Phone\nval c = Phone.ACCENT\n", "kit-boundary"),
    (
        "kit-color-phone-qualified",
        KT,
        "val c = app.hudcompanion.uitokens.generated.Color.Phone.ACCENT\n",
        "kit-boundary",
    ),
    *[
        (f"theme-{group}-{member}", KT, f"{GEN}{group}\nval v = {group}.{member}\n", "theme-bypass")
        for group, member in _GROUP_READS
    ],
    (
        "theme-star-import",
        KT,
        "import app.hudcompanion.uitokens.generated.*\nval v = Space.Phone.S_DP\n",
        "theme-bypass",
    ),
    ("theme-qualified", KT, "val v = app.hudcompanion.uitokens.generated.Space.Phone.S_DP\n", "theme-bypass"),
    ("theme-const-import", KT, f"{GEN}Space.Phone.S_DP\n", "theme-bypass"),
    (
        "theme-in-the-geometry-file",
        KIT_KT.replace("Thing", "KitGeometry"),
        f"{GEN}Space\nval a = Space.Phone.S_DP\n",
        "theme-bypass",
    ),
    (
        "theme-in-debug-source",
        APP_DEBUG + "DiagnosticModel.kt",
        f"{GEN}Type\nval a = Type.Phone.BODY_LINE_SP\n",
        "theme-bypass",
    ),
    (
        "theme-in-the-tokens-module",
        UITOKENS_PKG + "Other.kt",
        f"{GEN}Space\nval a = Space.Phone.S_DP\n",
        "theme-bypass",
    ),
]
VIEW_CONTROLS = [
    (
        "view-zero",
        KT,
        "val p = style.px(0)\nview.setPadding(0, 0, 0, 0)\nval l = LinearLayout.LayoutParams(0, WRAP, 1f)\n",
    ),
    ("view-layout-weight-is-no-size", KT, "val l = LinearLayout.LayoutParams(MATCH, WRAP, 1f)\n"),
    ("view-no-number", KT, "val p = style.px(contentDp)\nval q = style.spPx(line)\ncard.elevation = raised\n"),
    ("view-unit-ratio-const", KT, "const val NANOS_PER_MS = 1_000_000L\n"),
    ("view-const-zero", KT, "const val GAP_DP = 0\nconst val ICON_DP: Int = BASE_DP\n"),
    ("view-in-comment-and-string", KT, '// px(16) cornerRadius = 8f\nval s = "setPadding(8, 8, 8, 8) Button("\n'),
    ("view-marker", KT, "val p = style.px(16) // ui-literal-ok: legacy\n"),
    (
        "view-outside-the-phone-ui",
        GLASSES_KT,
        f"const val STEP_MS = 5_000L\nval c = 0xFF112233\nval b = Button(c)\n{TOUCH_FLOOR}",
    ),
    ("colour-transparent", KT, "val c = Color.TRANSPARENT\n"),
    ("colour-short-and-long-hex-are-no-colour", KT, "val mask = 0xFF\nval id = 0x1234\nval k = 0x0123456789ABCDEFL\n"),
    (
        "kit-components-by-name",
        KT,
        "val v = KitButton(context)\nval s = SwitchView(context)\nval m = MiniSwitch(context)\n",
    ),
    ("kit-widget-type-only", KT, "import android.widget.TextView\nfun f(v: TextView) = v.text\n"),
    (
        "kit-widgets-inside-the-kit",
        KIT_KT,
        "val v = TextView(context)\nval d = GradientDrawable()\nToast.makeText(c, t, 0)\n",
    ),
    *[
        (
            f"kit-mirror-renderer-{name}",
            f"{APP_MAIN}ui/home/{name}.kt",
            "val d = GradientDrawable()\nval v = ImageView(context)\n",
        )
        for name in ("GlassesPictureView", "CopyDrawing", "DotDigits")
    ],
    ("kit-time-picker", APP_MAIN + "ui/pages/TodoPage.kt", "TimePickerDialog(context, listener, h, m, true).show()\n"),
    *[
        (
            f"kit-nr8-{name}",
            f"{APP_MAIN}{name}.kt",
            "val b = Button(context)\nval t = TextView(context)\nval e = EditText(context)\n",
        )
        for name in ("enroll/EnrollActivity", "ui/StorageErrorActivity")
    ],
    ("theme-hud-reads", KT, f"{GEN}Hud\n{GEN}Color\nval w = Hud.Canvas.W_PX\nval c = Color.Hud.FG\n"),
    ("theme-hud-groups", KT, f"{GEN}Space\n{GEN}Size\nval a = Space.Hud.MARGIN_PX\nval b = Size.Hud.X_PX\n"),
    (
        "theme-reserved-on-a-safe-surface",
        SHELL_PKG + "SafeSurface.kt",
        f"{GEN}Reserved\nval c = Reserved.Safe.SURFACE_LIGHT\n",
    ),
    ("theme-touch-floor", KT, TOUCH_FLOOR),
    (
        "theme-in-kit-style",
        SHELL_PKG + "kit/KitStyle.kt",
        f"{GEN}Space\n{GEN}Color\nval a = Space.Phone.S_DP\nval c = Color.Phone.ACCENT\n",
    ),
    ("theme-in-the-theme-loader", UITOKENS_PKG + "ThemeLoader.kt", f"{GEN}Radius\nval v = Radius.CONTAINER_DP\n"),
    (
        "theme-foreign-import-wins-over-star",
        KT,
        "import app.hudcompanion.uitokens.generated.*\nimport android.graphics.Color\nval c = Color.TRANSPARENT\n",
    ),
    ("theme-names-without-import", KT, "val v = Space.Phone.S_DP\nval w = other.Type.Phone.BODY_SP\n"),
    ("theme-import-alone-is-no-read", KT, f"{GEN}Space\nval unrelated = 1\n"),
    ("theme-marker", KT, f"{GEN}Space\nval v = Space.Phone.S_DP // ui-literal-ok: pinned by a test\n"),
]

# (id, path, source, rule that must be among the findings)
NEGATIVES = [
    ("padding", KT, "val m = Modifier.padding(16.dp)\n", "dp-sp-literal"),
    ("float-dp", KT, "val m = Modifier.size(1.5.dp)\n", "dp-sp-literal"),
    ("dp-ctor", KT, "val m = Modifier.size(Dp(24f))\n", "dp-sp-literal"),
    ("text-unit", KT, "val t = TextUnit(14f, TextUnitType.Sp)\n", "dp-sp-literal"),
    ("sum-of-literals", KT, "val m = Modifier.padding((8 + 4).dp)\n", "dp-sp-literal"),
    ("rounded", KT, "val s = RoundedCornerShape(8.dp)\n", "radius-literal"),
    ("rounded-percent", KT, "val s = RoundedCornerShape(50)\n", "radius-literal"),
    ("corner-size", KT, "val s = CornerSize(percent = 30)\n", "radius-literal"),
    ("xml-dimen", VALUES_XML, '<resources><dimen name="x">12dp</dimen></resources>\n', "xml-dimen"),
    ("xml-attr-sp", LAYOUT_XML, '<TextView android:textSize="14sp" />\n', "xml-dimen"),
    ("font-size", KT, "val t = Text(fontSize = 14.sp)\n", "font-literal"),
    ("font-size-float", KT, "val t = Text(fontSize = 14f)\n", "font-literal"),
    ("colour-hex", KT, "val c = Color(0xFF112233)\n", "colour-literal"),
    ("colour-channels", KT, "val c = Color(255, 0, 0)\n", "colour-literal"),
    ("colour-string", KT, 'val c = Color.parseColor("#112233")\n', "colour-literal"),
    ("colour-named", KT, "val c = Color.Red\n", "colour-named"),
    ("colour-platform", KT, "val c = Color.BLACK\n", "colour-named"),
    ("font-family", KT, "val f = FontFamily(Font(R.font.x))\n", "font-literal"),
    ("xml-colour", VALUES_XML, '<resources><color name="x">#112233</color></resources>\n', "xml-colour"),
    ("xml-colour-short", LAYOUT_XML, '<View android:background="#fff" />\n', "xml-colour"),
    (
        "xml-colour-alpha",
        "android/app/src/main/res/drawable/d.xml",
        '<shape android:color="#80112233" />\n',
        "xml-colour",
    ),
    ("reserved-object", KT, "val c = Reserved.Safe.SURFACE_LIGHT\n", "reserved-role"),
    ("reserved-field", KT, "val c = theme.safeSurface\n", "reserved-role"),
    ("reserved-key", KT, 'val k = "status.critical"\n', "reserved-role"),
    ("reserved-xml", VALUES_XML, '<resources><color name="status_ok">@color/x</color></resources>\n', "reserved-role"),
    ("marker-no-reason", KT, "val m = Modifier.padding(16.dp) // ui-literal-ok\n", "marker"),
    ("marker-empty-reason", KT, "val m = Modifier.padding(16.dp) // ui-literal-ok:   \n", "marker"),
    ("marker-not-last", KT, "val m = 16.dp /* ui-literal-ok: x */ + 1.dp\n", "marker"),
    ("marker-xml-no-reason", VALUES_XML, '<dimen name="x">12dp</dimen> <!-- ui-literal-ok -->\n', "marker"),
    ("literal-in-template", KT, 'val s = "pad ${16.dp}"\n', "dp-sp-literal"),
    ("literal-after-quote-char", KT, "val q = '\"'; val m = 16.dp\n", "dp-sp-literal"),
    ("literal-after-block", KT, "/* a /* b */ still comment */ val m = 16.dp\n", "dp-sp-literal"),
    ("literal-after-raw", KT, 'val r = """x"""; val m = 16.dp\n', "dp-sp-literal"),
    ("marker-in-string-is-no-marker", KT, 'val m = 16.dp; val s = "// ui-literal-ok: x"\n', "dp-sp-literal"),
]
NEGATIVES += VIEW_NEGATIVES

# (id, path, source): no finding at all
CONTROLS = [
    ("line-comment", KT, "// Modifier.padding(16.dp) Color(0xFF112233) Color.Red\nval a = 1\n"),
    ("block-comment", KT, "/* padding(16.dp) */ val a = 1\n"),
    ("nested-block-comment", KT, "/* outer /* inner 16.dp */ still 8.dp */ val a = 1\n"),
    ("kdoc", KT, "/**\n * Uses RoundedCornerShape(8.dp) and fontSize = 14.sp in prose.\n */\nval a = 1\n"),
    ("string", KT, 'val s = "padding(16.dp) and Color.Red"\n'),
    ("raw-string", KT, 'val s = """\n  16.dp\n  Color(0xFF000000)\n"""\n'),
    ("raw-string-quotes", KT, 'val s = """say "16.dp" """\nval a = 1\n'),
    ("escaped-quote", KT, 'val s = "a \\" 16.dp \\" b"\nval a = 1\n'),
    ("char-quote", KT, "val q = '\"'\nval a = 1\n"),
    ("char-apostrophe", KT, "val q = '\\''\nval a = 1\n"),
    ("template-name", KT, 'val s = "pad $a and ${b.c}"\n'),
    ("backtick-name", KT, "fun `padding 16.dp is wrong`() = Unit\n"),
    ("zero-dp", KT, "val m = Modifier.padding(0.dp)\n"),
    ("token-dp", KT, "val m = Modifier.padding(Space.Phone.M_DP.dp)\n"),
    ("token-sp", KT, "val t = Text(fontSize = Type.Phone.BODY_SP.sp)\n"),
    ("transparent", KT, "val c = Color.Transparent\n"),
    ("adapter-call", KT, "val c = Color(argb)\nval d = Dp.Hairline\nval e = Dp.Unspecified\n"),
    ("shape-token", KT, "val s = RoundedCornerShape(TokenAdapter.dp(Radius.CONTAINER_DP))\n"),
    ("marker", KT, "val m = Modifier.padding(16.dp) // ui-literal-ok: tokens adapter\n"),
    ("marker-block", KT, "val m = Modifier.padding(16.dp) /* ui-literal-ok: tokens adapter */\n"),
    (
        "reserved-in-comment",
        KT,
        "// Reserved.Safe.SURFACE_LIGHT and safe.surface are drawn by SafeSurface\nval a = 1\n",
    ),
    ("xml-zero", LAYOUT_XML, '<View android:layout_width="0dp" />\n'),
    ("xml-token", LAYOUT_XML, '<View android:padding="@dimen/space_4dp" />\n'),
    ("xml-comment", VALUES_XML, "<resources><!-- <dimen>12dp</dimen> #112233 --></resources>\n"),
    ("xml-marker", VALUES_XML, '<dimen name="x">12dp</dimen> <!-- ui-literal-ok: legacy -->\n'),
    ("xml-text-hash", VALUES_XML, '<string name="s">Issue #123456 &#169;</string>\n'),
    ("xml-colour-outside-values", "android/app/src/main/res/xml/rules.xml", '<x a="#112233" />\n'),
    ("xml-reference", VALUES_XML, '<color name="surface">@color/base</color>\n'),
]
CONTROLS += VIEW_CONTROLS
