package app.andy.ui.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

/**
 * Andy design system — a compact, high-contrast workspace theme.
 *
 * Visual language: near-black / warm-off-white surfaces, hairline borders,
 * compact 8dp controls, system sans + monospace metadata, and single blue action accent.
 *
 * Shape scale: tag 4dp · control 8dp · card/menu 12dp · composer/message 16dp · pill 999dp.
 * Color scale: canvas `#000000` / `#FCFCFC`, surface `#0D0D0D` / `#FFFFFF`,
 * sidebar `#000000` / `#FAFAFA`, action blue `#346BF1` / `#1B4ED8`.
 *
 * Tokens flow: [AndySemanticTokens] → CompositionLocal → atoms → molecules → screens.
 */
enum class AndyTint(val id: String, val label: String, val color: Color) {
    // Keep persisted ids and the legacy enum for existing workspaces. Andy uses one fixed
    // action blue; the selected tint is retained in storage but no longer repaints surfaces.
    Default("andy-blue", "Andy blue", Color(0xFF346BF1)),
    Sky("sky", "Sky", Color(0xFF38BDF8)),
    Azure("azure", "Azure", Color(0xFF3B82F6)),
    Indigo("indigo", "Indigo", Color(0xFF6366F1)),
    Violet("violet", "Violet", Color(0xFF8B5CF6)),
    Purple("purple", "Purple", Color(0xFFA855F7)),
    Fuchsia("fuchsia", "Fuchsia", Color(0xFFD946EF)),
    Pink("pink", "Pink", Color(0xFFEC4899)),
    Rose("rose", "Rose", Color(0xFFFB7185)),
    Coral("coral", "Coral", Color(0xFFFB7C65)),
    Orange("orange", "Orange", Color(0xFFFB923C)),
    Amber("amber", "Amber", Color(0xFFFBBF24)),
    Gold("gold", "Gold", Color(0xFFEAB308)),
    Lime("lime", "Lime", Color(0xFFA3E635)),
    Green("green", "Green", Color(0xFF4ADE80)),
    Emerald("emerald", "Emerald", Color(0xFF34D399)),
    Teal("teal", "Teal", Color(0xFF14B8A6)),
    Aqua("aqua", "Aqua", Color(0xFF22D3EE)),
    Steel("steel", "Steel", Color(0xFF94A3B8)),
    White("white", "Silver", Color(0xFFE2E8F0));

    companion object {
        fun fromId(id: String): AndyTint = entries.firstOrNull { it.id == id } ?: Default
    }
}

/**
 * Background treatment independent of accent tint.
 *
 * The dark theme uses a true-black canvas and the light theme uses a zinc-25 canvas. The legacy `Tinted`
 * value remains a persisted alias that now resolves to the dark palette.
 */
enum class AndySurfaceMode(val id: String, val label: String) {
    Tinted("tinted", "Dark"),
    PitchBlack("pitch-black", "Dark"),
    Light("light", "Light");

    val isLight: Boolean get() = this == Light

    companion object {
        fun fromId(id: String): AndySurfaceMode = entries.firstOrNull { it.id == id } ?: Tinted
    }
}

/** Named color roles for the Andy palettes. */
object AndyPalette {
    // Dark palette roles
    val Background = Color(0xFF000000)
    val Tertiary = Color(0xFF0A0A0A)
    val Surface = Color(0xFF111111)
    val Card = Color(0xFF0D0D0D)
    val Message = Color(0xFF141414)

    // Legacy aliases kept for call sites outside the theme module.
    val Void = Background
    val Carbon = Tertiary
    val Obsidian = Background
    val Graphite = Surface
    val Smoke = Color(0xFF191919)
    val Ash = Color(0xFF525252)
    val Fog = Color(0xFF818181)
    val Mist = Color(0xFFA3A3A3)
    val Bone = Color(0xFFE4E4E7)
    val Paper = Color(0xFFF5F5F5)

    // Light palette roles
    val LightCanvas = Color(0xFFFCFCFC)
    val LightSidebar = Color(0xFFFAFAFA)
    val LightBorder = Color(0xFFE4E4E7)
    val LightInput = Color(0xFFD4D4D8)
    val LightText = Color(0xFF27272A)
    val LightMuted = Color(0xFF71717B)
    val LightMessage = Color(0xFFF4F4F5)

    // Action / status
    val ActionBlue = Color(0xFF346BF1)
    val ActionBlueLight = Color(0xFF1B4ED8)
    val ActionBlueHover = Color(0xFF3061D9)
    val PulseGreen = Color(0xFF10B981)
    val GreenForeground = Color(0xFF34D399)
    val CoralRed = Color(0xFFFB414A)
    val RedForeground = Color(0xFFFF6467)
    val Amber = Color(0xFFFBBF24)
    val AmberLight = Color(0xFFD97706)
    val AcidLime = Amber
    val SignalTeal = Color(0xFF38BDF8)
    val IrisViolet = Color(0xFF818CF8)
    val Lavender = Color(0xFFA78BFA)
}

data class AndyTonalPalette(
    val neutral100: Color,
    val neutral200: Color,
    val neutral300: Color,
    val neutral400: Color,
    val neutral500: Color,
    val neutral600: Color,
    val neutral700: Color,
    val neutral750: Color,
    val neutral800: Color,
    val neutral850: Color,
    val neutral900: Color,
    val border: Color,
    val borderMedium: Color,
    val windowBg: Color,
    val sidebarBg: Color,
    val paneBg: Color,
    val contentBg: Color,
    val surfaceHover: Color,
    val surfaceSelected: Color,
    val surfaceRaised: Color,
    /** Popover / card surface. */
    val surfacePopover: Color,
    /** Input and emphasized chrome border. */
    val borderEmphasized: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textTertiary: Color,
    val textDisabled: Color,
) {
    val background: Color get() = windowBg
    val surface: Color get() = surfacePopover
    val tertiary: Color get() = sidebarBg

    companion object {
        fun from(tint: Color, surfaceMode: AndySurfaceMode): AndyTonalPalette = when (surfaceMode) {
            AndySurfaceMode.Light -> light()
            AndySurfaceMode.PitchBlack, AndySurfaceMode.Tinted -> dark()
        }

        /** Legacy alias: surfaces are no longer washed with accent hues. */
        @Suppress("UNUSED_PARAMETER")
        fun tinted(tint: Color): AndyTonalPalette = dark()

        /** Dark theme — true-black canvas/sidebar, lifted charcoal surfaces, 8% hairline borders. */
        fun dark() = AndyTonalPalette(
            neutral100 = Color(0xFFF5F5F5),
            neutral200 = Color(0xFFE5E5E5),
            neutral300 = Color(0xFFA3A3A3),
            neutral400 = Color(0xFF818181),
            neutral500 = Color(0xFF525252),
            neutral600 = Color(0xFF262626),
            neutral700 = Color(0xFF1A1B1B),
            // User message bubble / selected nav surface.
            neutral750 = Color(0xFF141414),
            neutral800 = Color(0xFF111111),
            neutral850 = Color(0xFF0A0A0A),
            neutral900 = Color(0xFF000000),
            border = Color(0x14FFFFFF),
            borderMedium = Color(0x14FFFFFF),
            windowBg = Color(0xFF000000),
            sidebarBg = Color(0xFF000000),
            paneBg = Color(0xFF000000),
            contentBg = Color(0xFF000000),
            surfaceHover = Color(0xFF131313),
            surfaceSelected = Color(0xFF1A1B1B),
            surfaceRaised = Color(0xFF111111),
            surfacePopover = Color(0xFF0D0D0D),
            borderEmphasized = Color(0xFF2A2A2A),
            textPrimary = Color(0xFFF5F5F5),
            textSecondary = Color(0xFFA3A3A3),
            textTertiary = Color(0xFF818181),
            textDisabled = Color(0xFF525252),
        )

        /** Light theme — zinc-25 canvas, zinc-50 sidebar, white cards, zinc hairlines. */
        fun light() = AndyTonalPalette(
            neutral100 = Color(0xFF18181B),
            neutral200 = Color(0xFF27272A),
            neutral300 = Color(0xFF3F3F46),
            neutral400 = Color(0xFF52525B),
            neutral500 = Color(0xFF71717B),
            neutral600 = Color(0xFFA1A1AA),
            neutral700 = Color(0xFFF4F4F5),
            neutral750 = Color(0xFFF4F4F5),
            neutral800 = Color(0xFFFFFFFF),
            neutral850 = Color(0xFFFAFAFA),
            neutral900 = Color(0xFFFCFCFC),
            border = Color(0xFFE4E4E7),
            borderMedium = Color(0xFFE4E4E7),
            windowBg = Color(0xFFFCFCFC),
            sidebarBg = Color(0xFFFAFAFA),
            paneBg = Color(0xFFFCFCFC),
            contentBg = Color(0xFFFCFCFC),
            surfaceHover = Color(0xFFF4F4F5),
            surfaceSelected = Color(0xFFFFFFFF),
            surfaceRaised = Color(0xFFFFFFFF),
            surfacePopover = Color(0xFFFFFFFF),
            borderEmphasized = Color(0xFFD4D4D8),
            textPrimary = Color(0xFF27272A),
            textSecondary = Color(0xFF52525B),
            textTertiary = Color(0xFF71717B),
            textDisabled = Color(0xFFA1A1AA),
        )
    }
}

fun windowBackgroundForTint(
    tintId: String,
    surfaceModeId: String = AndySurfaceMode.PitchBlack.id,
): Color = AndyTonalPalette.from(
    AndyTint.fromId(tintId).color,
    AndySurfaceMode.fromId(surfaceModeId),
).windowBg

/** Snapshot of semantic colors for CompositionLocal propagation (atomic token layer). */
data class AndySemanticTokens(
    val palette: AndyTonalPalette,
    val accent: Color,
    val accentHover: Color,
    val accentPressed: Color,
    val accentSubtle: Color,
    val accentBorder: Color,
    val accentMuted: Color,
    val neutralFill: Color,
    val skeleton: Color,
    val onAccent: Color,
    val success: Color,
    val successSoft: Color,
    val successSubtle: Color,
    val warning: Color,
    val error: Color,
    val diffAddBg: Color,
    val diffRemoveBg: Color,
    val isLight: Boolean,
) {
    companion object {
        fun from(colors: AndyColorsState): AndySemanticTokens {
            val isLight = colors.isLight
            val accent = if (isLight) AndyPalette.ActionBlueLight else AndyPalette.ActionBlue
            val accentHover = if (isLight) Color(0xFF1846C4) else AndyPalette.ActionBlueHover
            val accentMuted = accent.copy(alpha = if (isLight) 0.14f else 0.22f)
            val neutralFill = colors.tonalPalette.surfaceHover
            val success = if (isLight) Color(0xFF059669) else AndyPalette.GreenForeground
            val warning = if (isLight) AndyPalette.AmberLight else AndyPalette.Amber
            val error = if (isLight) Color(0xFFDC2626) else AndyPalette.CoralRed
            return AndySemanticTokens(
                palette = colors.tonalPalette,
                accent = accent,
                accentHover = accentHover,
                accentPressed = if (isLight) Color(0xFF153DA8) else Color(0xFF2A56C4),
                accentSubtle = accentMuted,
                accentBorder = accent,
                accentMuted = accentMuted,
                neutralFill = neutralFill,
                skeleton = neutralFill,
                onAccent = Color.White,
                success = success,
                successSoft = success,
                successSubtle = success.copy(alpha = if (isLight) 0.12f else 0.16f),
                warning = warning,
                error = error,
                diffAddBg = success.copy(alpha = 0.10f),
                diffRemoveBg = error.copy(alpha = 0.10f),
                isLight = isLight,
            )
        }
    }
}

internal val LocalAndyTokens = compositionLocalOf<AndySemanticTokens> {
    error("AndyTheme not applied")
}

@Composable
fun andyTokens(): AndySemanticTokens = LocalAndyTokens.current

/** Mutable theme state — updated by [AndyTheme]; exposed via [LocalAndyTokens]. */
data class AndyColorsState(
    val selectedTint: AndyTint,
    val selectedSurfaceMode: AndySurfaceMode,
    val tonalPalette: AndyTonalPalette,
) {
    val isLight: Boolean get() = selectedSurfaceMode.isLight
}

object AndyColors {
    private var state by mutableStateOf(
        AndyColorsState(
            selectedTint = AndyTint.Default,
            selectedSurfaceMode = AndySurfaceMode.PitchBlack,
            tonalPalette = AndyTonalPalette.from(AndyTint.Default.color, AndySurfaceMode.PitchBlack),
        ),
    )

    fun selectTint(id: String, surfaceModeId: String = AndySurfaceMode.PitchBlack.id): AndySemanticTokens {
        val tint = AndyTint.fromId(id)
        val surfaceMode = AndySurfaceMode.fromId(surfaceModeId)
        if (state.selectedTint != tint || state.selectedSurfaceMode != surfaceMode) {
            state = AndyColorsState(
                selectedTint = tint,
                selectedSurfaceMode = surfaceMode,
                tonalPalette = AndyTonalPalette.from(tint.color, surfaceMode),
            )
        }
        return AndySemanticTokens.from(state)
    }

    internal fun currentState(): AndyColorsState = state

    val isLight: Boolean get() = state.isLight

    val Neutral100 get() = state.tonalPalette.neutral100
    val Neutral200 get() = state.tonalPalette.neutral200
    val Neutral300 get() = state.tonalPalette.neutral300
    val Neutral400 get() = state.tonalPalette.neutral400
    val Neutral500 get() = state.tonalPalette.neutral500
    val Neutral600 get() = state.tonalPalette.neutral600
    val Neutral700 get() = state.tonalPalette.neutral700
    val Neutral750 get() = state.tonalPalette.neutral750
    val Neutral800 get() = state.tonalPalette.neutral800
    val Neutral850 get() = state.tonalPalette.neutral850
    val Neutral900 get() = state.tonalPalette.neutral900
    val tonalPaletteBorder get() = state.tonalPalette.border
    val BorderMedium get() = state.tonalPalette.borderMedium

    val WindowBg get() = state.tonalPalette.windowBg
    val SidebarBg get() = state.tonalPalette.sidebarBg
    val PaneBg get() = state.tonalPalette.paneBg
    val ContentBg get() = state.tonalPalette.contentBg
    val SurfaceHover get() = state.tonalPalette.surfaceHover
    val SurfaceSelected get() = state.tonalPalette.surfaceSelected
    val SurfaceRaised get() = state.tonalPalette.surfaceRaised
    val SurfacePopover get() = state.tonalPalette.surfacePopover
    val Background get() = state.tonalPalette.windowBg
    val Surface get() = state.tonalPalette.surfacePopover
    val Tertiary get() = state.tonalPalette.sidebarBg
    val BorderEmphasized get() = state.tonalPalette.borderEmphasized
    val TextPrimaryToken get() = state.tonalPalette.textPrimary
    val TextSecondaryToken get() = state.tonalPalette.textSecondary
    val TextTertiary get() = state.tonalPalette.textTertiary
    val TextTertiaryToken get() = state.tonalPalette.textTertiary
    val TextDisabled get() = state.tonalPalette.textDisabled

    private val accent get() = if (isLight) AndyPalette.ActionBlueLight else AndyPalette.ActionBlue

    // Legacy action aliases now resolve to the single action blue.
    val Orange get() = accent
    val OrangeHover get() = if (isLight) Color(0xFF1846C4) else AndyPalette.ActionBlueHover
    val OrangePressed get() = if (isLight) Color(0xFF153DA8) else Color(0xFF2A56C4)
    val OrangeSubtle get() = accent.copy(alpha = if (isLight) 0.10f else 0.16f)
    val OrangeBorder get() = accent.copy(alpha = if (isLight) 0.36f else 0.44f)
    val Green get() = if (isLight) Color(0xFF059669) else AndyPalette.GreenForeground
    val GreenSoft get() = Green
    val GreenSubtle get() = Green.copy(alpha = if (isLight) 0.12f else 0.16f)
    val Blue get() = accent
    val Warning get() = if (isLight) AndyPalette.AmberLight else AndyPalette.Amber
    val Error get() = if (isLight) Color(0xFFDC2626) else AndyPalette.CoralRed

    /** Full-row diff tinting — added/removed lines and diff-stat chips share these. */
    val DiffAddBg get() = Green.copy(alpha = 0.10f)
    val DiffRemoveBg get() = Error.copy(alpha = 0.10f)
}

/** Packed opaque ARGB for colors crossing into native/engine surfaces. */
fun Color.toOpaqueArgbInt(): Int {
    val r = (red * 255f).roundToInt().coerceIn(0, 255)
    val g = (green * 255f).roundToInt().coerceIn(0, 255)
    val b = (blue * 255f).roundToInt().coerceIn(0, 255)
    return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
}

/** Translucency scale for surfaces stacked over other content (raised panels, popovers). */
object AndyOverlay {
    val Subtle = 0.55f
    val Medium = 0.72f
    val Strong = 0.90f
}

/** Shared spacing scale (4/8/12/16/24/32…). */
object AndySpace {
    val Space1 = 4.dp
    val Space2 = 8.dp
    val Space3 = 12.dp
    val Space4 = 16.dp
    val Space5 = 20.dp
    val Space6 = 24.dp
    val Space7 = 28.dp
    val Space8 = 32.dp
}

/** Radius scale: tag 4 · control 8 · card 12 · composer 16. */
object AndyRadius {
    val Tag = 4.dp
    val Interactive = 8.dp
    val Control = 8.dp
    val Row = 8.dp
    val Menu = 12.dp
    /** Cards, panels, sheets — container radius. */
    val Sheet = 12.dp
    /** Chat composer and user turns — 16dp rounded corners. */
    val Chat = 16.dp
    val Window = 16.dp
    val Pill = 999.dp
}

/** Shared corner shapes — prefer these over ad-hoc [RoundedCornerShape] at call sites. */
object AndyShape {
    val Tag = RoundedCornerShape(AndyRadius.Tag)
    val Interactive = RoundedCornerShape(AndyRadius.Interactive)
    val Row = RoundedCornerShape(AndyRadius.Row)
    val Menu = RoundedCornerShape(AndyRadius.Menu)
    val Sheet = RoundedCornerShape(AndyRadius.Sheet)
    val Chat = RoundedCornerShape(AndyRadius.Chat)
    val Window = RoundedCornerShape(AndyRadius.Window)
}

/** Workspace layout + control metrics. */
object AndyLayout {
    val ToolbarHeight = 52.dp
    val SidebarWidth = 224.dp
    val SidebarCollapsedWidth = 52.dp
    val ListWidth = 280.dp
    val SidebarRowHeight = 32.dp
    val ControlHeightXs = 22.dp
    val ControlHeightSm = 28.dp
    val ControlHeightMd = 32.dp
    val ControlHeightLg = 36.dp
    /** Compact single-line text field. */
    val FieldHeight = 32.dp
    val ToolbarButtonSize = 28.dp
    val IconSm = 14.dp
    val IconMd = 16.dp
    val IconLg = 18.dp
    val IconHitArea = 28.dp
    val ContentMaxWidth = 736.dp
    /** Chat column max width: 46rem. */
    val ChatContentMaxWidth = 736.dp
    /** Leading accent bar width retained for call-site compatibility. */
    val NavAccentBar = 3.dp
}

/** Shared motion — drawer easing and fast interaction transitions. */
object AndyMotion {
    const val FastMs = 150
    const val StandardMs = 175
    const val SpatialMs = 380
    const val MediumMs = 380
    const val MicroMinMs = 130
    const val MicroMaxMs = 230
    const val SmallMinMs = 175
    const val SmallMaxMs = 230

    /** `--ease-drawer: cubic-bezier(0.32, 0.72, 0, 1)` */
    val DrawerEasing = CubicBezierEasing(0.32f, 0.72f, 0f, 1f)
    val StandardEasing = CubicBezierEasing(0.24f, 1f, 0.4f, 1f)

    fun <T> standardTween(durationMillis: Int = StandardMs) = tween<T>(
        durationMillis = durationMillis,
        easing = StandardEasing,
    )

    fun <T> drawerTween(durationMillis: Int = SpatialMs) = tween<T>(
        durationMillis = durationMillis,
        easing = DrawerEasing,
    )
}

object AndyStroke {
    /** Hairline separators between panes and rows (8% white / zinc-200). */
    val Hairline = 1.dp
    /** Invisible drag target width for vertical pane resize handles. */
    val PaneHandleHitWidth = 10.dp
    /** Invisible drag target height for horizontal pane resize handles. */
    val PaneHandleHitHeight = 10.dp
}

/**
 * System UI face for chrome and labels. Paths, commands, and runtime details
 * stay monospaced so dense developer information remains scannable.
 */
val DisplayFont = FontFamily.SansSerif
val MonoFont = FontFamily.Monospace

val Ink get() = AndyColors.WindowBg
val Panel get() = AndyColors.PaneBg
val PanelSoft get() = AndyColors.SurfaceRaised
val Background get() = AndyColors.Background
val Surface get() = AndyColors.Surface
val Tertiary get() = AndyColors.Tertiary
/** Emphasized chrome for inputs, toggles, and focused controls. */
val Border get() = AndyColors.BorderEmphasized
/** Quiet hairlines for pane/rail/card dividers and structural borders. */
val PaneDividerTint get() = AndyColors.BorderMedium
val TextPrimary get() = AndyColors.TextPrimaryToken
val TextSecondary get() = AndyColors.TextSecondaryToken
val Rust get() = AndyColors.Orange
val Green get() = AndyColors.Green
val Cyan get() = AndyColors.Blue
val Yellow get() = AndyColors.Warning
val Red get() = AndyColors.Error

@Composable
fun AndyTheme(
    tintId: String = AndyTint.Default.id,
    surfaceModeId: String = AndySurfaceMode.PitchBlack.id,
    content: @Composable () -> Unit,
) {
    val tokens = remember(tintId, surfaceModeId) { AndyColors.selectTint(tintId, surfaceModeId) }
    val palette = tokens.palette
    val onAccent = tokens.onAccent
    val colorScheme = if (tokens.isLight) {
        lightColorScheme(
            primary = tokens.accent,
            onPrimary = onAccent,
            primaryContainer = tokens.accentSubtle,
            onPrimaryContainer = tokens.accent,
            secondary = tokens.success,
            onSecondary = Color.White,
            secondaryContainer = tokens.successSubtle,
            onSecondaryContainer = tokens.success,
            tertiary = palette.sidebarBg,
            onTertiary = palette.textPrimary,
            background = palette.windowBg,
            onBackground = palette.textPrimary,
            surface = palette.surfacePopover,
            onSurface = palette.textPrimary,
            surfaceVariant = palette.surfaceRaised,
            onSurfaceVariant = palette.textSecondary,
            surfaceTint = tokens.accent,
            outline = palette.border,
            outlineVariant = palette.borderMedium,
            error = tokens.error,
            onError = Color.White,
            errorContainer = tokens.error.copy(alpha = 0.12f),
            onErrorContainer = tokens.error,
            scrim = Color.Black.copy(alpha = 0.32f),
            inverseSurface = palette.textPrimary,
            inverseOnSurface = palette.windowBg,
            inversePrimary = tokens.accent,
        )
    } else {
        darkColorScheme(
            primary = tokens.accent,
            onPrimary = onAccent,
            primaryContainer = tokens.accentSubtle,
            onPrimaryContainer = tokens.accent,
            secondary = tokens.success,
            onSecondary = Color(0xFF000000),
            secondaryContainer = tokens.successSubtle,
            onSecondaryContainer = tokens.success,
            tertiary = palette.sidebarBg,
            onTertiary = palette.textPrimary,
            background = palette.windowBg,
            onBackground = palette.textPrimary,
            surface = palette.surfacePopover,
            onSurface = palette.textPrimary,
            surfaceVariant = palette.surfaceRaised,
            onSurfaceVariant = palette.textSecondary,
            surfaceTint = tokens.accent,
            outline = palette.border,
            outlineVariant = palette.borderMedium,
            error = tokens.error,
            onError = Color(0xFF000000),
            errorContainer = tokens.error.copy(alpha = 0.16f),
            onErrorContainer = tokens.error,
            scrim = Color.Black.copy(alpha = 0.64f),
            inverseSurface = palette.textPrimary,
            inverseOnSurface = palette.windowBg,
            inversePrimary = tokens.accent,
        )
    }
    CompositionLocalProvider(LocalAndyTokens provides tokens) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = Typography(
                displayLarge = LocalTextStyle.current.copy(
                    fontFamily = DisplayFont,
                    fontSize = 26.sp,
                    lineHeight = 32.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = (-0.5).sp,
                ),
                displayMedium = LocalTextStyle.current.copy(
                    fontFamily = DisplayFont,
                    fontSize = 22.sp,
                    lineHeight = 28.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = (-0.4).sp,
                ),
                headlineLarge = LocalTextStyle.current.copy(
                    fontFamily = DisplayFont,
                    fontSize = 18.sp,
                    lineHeight = 24.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = (-0.25).sp,
                ),
                headlineMedium = LocalTextStyle.current.copy(
                    fontFamily = DisplayFont,
                    fontSize = 16.sp,
                    lineHeight = 22.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = (-0.15).sp,
                ),
                titleLarge = LocalTextStyle.current.copy(
                    fontFamily = DisplayFont,
                    fontSize = 15.sp,
                    lineHeight = 20.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
                titleMedium = LocalTextStyle.current.copy(
                    fontFamily = DisplayFont,
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    fontWeight = FontWeight.Medium,
                ),
                titleSmall = LocalTextStyle.current.copy(
                    fontFamily = DisplayFont,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    fontWeight = FontWeight.Medium,
                ),
                bodyLarge = LocalTextStyle.current.copy(
                    fontFamily = DisplayFont,
                    fontSize = 14.sp,
                    lineHeight = 22.sp,
                    fontWeight = FontWeight.Normal,
                ),
                bodyMedium = LocalTextStyle.current.copy(
                    fontFamily = DisplayFont,
                    fontSize = 13.sp,
                    lineHeight = 20.sp,
                    fontWeight = FontWeight.Normal,
                ),
                bodySmall = LocalTextStyle.current.copy(
                    fontFamily = DisplayFont,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    fontWeight = FontWeight.Normal,
                ),
                labelLarge = LocalTextStyle.current.copy(
                    fontFamily = DisplayFont,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    fontWeight = FontWeight.Medium,
                ),
                labelMedium = LocalTextStyle.current.copy(
                    fontFamily = DisplayFont,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    fontWeight = FontWeight.Normal,
                ),
                labelSmall = LocalTextStyle.current.copy(
                    fontFamily = DisplayFont,
                    fontSize = 11.sp,
                    lineHeight = 14.sp,
                    fontWeight = FontWeight.Medium,
                ),
            ),
            shapes = Shapes(
                extraSmall = RoundedCornerShape(AndyRadius.Tag),
                small = RoundedCornerShape(6.dp),
                medium = RoundedCornerShape(AndyRadius.Interactive),
                large = RoundedCornerShape(AndyRadius.Sheet),
                extraLarge = RoundedCornerShape(AndyRadius.Chat),
            ),
            content = content,
        )
    }
}
