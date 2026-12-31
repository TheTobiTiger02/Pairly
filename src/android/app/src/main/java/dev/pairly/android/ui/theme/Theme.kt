package dev.pairly.android.ui.theme

import android.os.Build
import android.provider.Settings
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Pairly's look: the phone's own. System font, Material shapes and, unless the user picks a color,
 * the colors Android takes from the wallpaper. Cards are plain tonal surfaces without edges or
 * shadows; the accent only marks actions, selection and state. Dark mode is dark gray rather than
 * black, and fills stay deep under white text there.
 * The Windows app uses the same accent names (ThemeManager.cs).
 */

/** System uses the wallpaper colors (Android 12+); older phones fall back to a quiet blue. */
enum class Accent { System, Indigo, Violet, Blue, Teal, Green, Amber, Coral, Pink }

enum class ThemeMode { System, Light, Dark }

object Space {
    val xs = 4.dp
    val s = 8.dp
    val m = 12.dp
    val l = 16.dp
    val xl = 20.dp
    val xxl = 24.dp
    val xxxl = 32.dp
    val touch = 48.dp
    val button = 48.dp
}

/** Details Material's theme has no slot for. */
@Immutable
data class PairlyStyle(
    val dark: Boolean,
    val cardRadius: Dp,
    val cardColor: Color,
    val cardBorder: BorderStroke?,
    /** Fill for brand marks. */
    val heroBrush: Brush,
    val onHero: Color,
    val buttonColor: Color,
    val onButton: Color,
    val iconContainer: Color,
    val onIconContainer: Color,
    val navContainer: Color,
    val navBorder: BorderStroke?,
    val navActive: Color,
    val onNavActive: Color,
    val navInactive: Color,
    val success: Color,
    val successContainer: Color,
    val warning: Color,
    val warningContainer: Color,
    /** Colors for illustrations (tour scenes). */
    val accents: List<Color>,
    val reduceMotion: Boolean
) {
    /** Things move into place quickly and settle without overshoot. */
    fun <T> spring(): FiniteAnimationSpec<T> =
        if (reduceMotion) tween(0) else spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow)

    fun offsetSpring(): FiniteAnimationSpec<IntOffset> = spring()
}

/** Icon and text colour on a [PairlyStyle.success] fill: dark on the light green of dark mode. */
val PairlyStyle.onSuccess: Color get() = if (success.luminance() > 0.5f) Color(0xFF0B2A1A) else Color.White

val LocalPairlyStyle = staticCompositionLocalOf {
    PairlyStyle(
        dark = false, cardRadius = 20.dp, cardColor = Color.White, cardBorder = null,
        heroBrush = SolidColor(Color.Black), onHero = Color.White,
        buttonColor = Color.Black, onButton = Color.White, iconContainer = Color.LightGray, onIconContainer = Color.Black,
        navContainer = Color.White, navBorder = null, navActive = Color.Black, onNavActive = Color.White, navInactive = Color.Gray,
        success = Color(0xFF1E8E3E), successContainer = Color(0xFFE3F8EE), warning = Color(0xFFB26A00), warningContainer = Color(0xFFFFF0D6),
        accents = listOf(Color.Gray), reduceMotion = false
    )
}

object Pairly {
    val style: PairlyStyle
        @Composable get() = LocalPairlyStyle.current
}

// --- Accent table (keep in sync with ThemeManager.cs) ---------------------------------------------

/** The accent on light grounds, and a light tone of it for dark grounds. */
private class Tones(val light: Color, val dark: Color)

private val tones = mapOf(
    Accent.Indigo to Tones(Color(0xFF4F46E5), Color(0xFFA5B4FC)),
    Accent.Violet to Tones(Color(0xFF6D3FD9), Color(0xFFC4B5FD)),
    Accent.Blue to Tones(Color(0xFF005FB8), Color(0xFF60CDFF)),
    Accent.Teal to Tones(Color(0xFF0F766E), Color(0xFF5EEAD4)),
    Accent.Green to Tones(Color(0xFF127536), Color(0xFF86EFAC)),
    Accent.Amber to Tones(Color(0xFFA14A06), Color(0xFFFCD34D)),
    Accent.Coral to Tones(Color(0xFFB03808), Color(0xFFFDBA9F)),
    Accent.Pink to Tones(Color(0xFFBE185D), Color(0xFFF9A8D4))
)

/** The accents a user can pick, with the color shown on their swatch. */
val pickableAccents: List<Accent> = Accent.entries.filter { it != Accent.System }

/** What System looks like without wallpaper colors. */
private val fallback = Tones(Color(0xFF3A5F91), Color(0xFFA9C7FF))

private fun tonesOf(accent: Accent): Tones = tones[accent] ?: fallback

/** The color buttons and switches get, in both modes. */
fun swatchColor(accent: Accent): Color = tones.getValue(accent).light

// Neutral grounds: the page, cards on it, and ink.
private val Paper = Color(0xFFF9F9FC)
private val PaperCard = Color(0xFFEDEEF3)
private val PaperRaised = Color(0xFFE6E8ED)
private val Hairline = Color(0xFFC6C8D0)
private val Ink = Color(0xFF191C20)
private val InkSoft = Color(0xFF45474E)
// Dark gray, not black: the ground, cards and raised surfaces are three clearly separate steps.
private val Night = Color(0xFF1B1D22)
private val NightCard = Color(0xFF272A30)
private val NightElevated = Color(0xFF32353B)
private val NightHairline = Color(0xFF44474E)
private val NightText = Color(0xFFE2E2E9)
private val NightTextSoft = Color(0xFFC2C5CD)
private val DarkInk = Color(0xFF14141A)

private fun contrastWithWhite(color: Color): Float = 1.05f / (color.luminance() + 0.05f)

/** Darkens a color until white text on it reads at 4.5:1; wallpaper colors come in any brightness. */
private fun underWhite(color: Color): Color {
    var result = color
    var step = 0
    while (contrastWithWhite(result) < 4.6f && step++ < 20) result = lerp(result, Color.Black, 0.06f)
    return result
}

/**
 * What buttons, the selected choice and switches are filled with, and the color on top. Dark mode
 * uses the deep light-mode tone under white too, so no pale surface sits on the dark ground; the
 * pale tone ([ColorScheme.primary]) stays for text, icons and marks. [systemTone] is the
 * wallpaper's light-mode primary.
 */
internal fun accentFill(accent: Accent, systemTone: Color? = null): Pair<Color, Color> =
    underWhite(if (accent == Accent.System && systemTone != null) systemTone else tonesOf(accent).light) to Color.White

private val errorLight = Color(0xFFB3261E)
private val errorDark = Color(0xFFFFB4AB)

/**
 * Material color scheme for an accent. [dynamic] is the wallpaper scheme in the same light/dark
 * mode, used only for [Accent.System].
 */
internal fun palette(accent: Accent, dark: Boolean, dynamic: ColorScheme? = null): ColorScheme {
    val system = dynamic.takeIf { accent == Accent.System }
    val tones = tonesOf(accent)
    val tone = system?.primary ?: if (dark) tones.dark else tones.light
    return if (!dark) lightColorScheme(
        primary = tone, onPrimary = Color.White,
        primaryContainer = system?.primaryContainer ?: lerp(tone, Color.White, 0.80f),
        onPrimaryContainer = system?.onPrimaryContainer ?: lerp(tone, Color.Black, 0.55f),
        secondary = InkSoft, onSecondary = Color.White,
        secondaryContainer = system?.primaryContainer ?: lerp(tone, Color.White, 0.80f),
        onSecondaryContainer = system?.onPrimaryContainer ?: lerp(tone, Color.Black, 0.55f),
        tertiary = Color(0xFF157F4C), onTertiary = Color.White,
        tertiaryContainer = Color(0xFFDDF1E5), onTertiaryContainer = Color(0xFF0B3B23),
        background = system?.surface ?: Paper, onBackground = system?.onSurface ?: Ink,
        surface = system?.surface ?: Paper, onSurface = system?.onSurface ?: Ink,
        surfaceVariant = system?.surfaceContainerHigh ?: PaperRaised, onSurfaceVariant = system?.onSurfaceVariant ?: InkSoft,
        surfaceContainerLowest = Color.White, surfaceContainerLow = system?.surfaceContainerLow ?: Color(0xFFF3F4F8),
        surfaceContainer = system?.surfaceContainer ?: PaperCard, surfaceContainerHigh = system?.surfaceContainerHigh ?: PaperRaised,
        surfaceContainerHighest = system?.surfaceContainerHighest ?: Color(0xFFDFE1E7),
        inverseSurface = Color(0xFF2E3036), inverseOnSurface = Color(0xFFF0F0F7),
        outline = Color(0xFF666A74), outlineVariant = system?.outlineVariant ?: Hairline,
        error = errorLight, errorContainer = Color(0xFFFFDAD6), onErrorContainer = Color(0xFF410002)
    ) else darkColorScheme(
        // Android's own dark surface is nearly black; each ground here is one step lighter.
        primary = tone, onPrimary = DarkInk,
        primaryContainer = system?.primaryContainer?.let(::underWhite) ?: lerp(NightCard, tones.light, 0.55f), onPrimaryContainer = Color.White,
        secondary = Color(0xFFD4D6DC), onSecondary = DarkInk,
        secondaryContainer = system?.primaryContainer?.let(::underWhite) ?: lerp(NightCard, tones.light, 0.55f), onSecondaryContainer = Color.White,
        tertiary = Color(0xFF86E0AE), onTertiary = Color(0xFF0B3B23),
        tertiaryContainer = Color(0xFF1D4A34), onTertiaryContainer = Color(0xFFC8F2D9),
        background = system?.surfaceContainer ?: Night, onBackground = NightText,
        surface = system?.surfaceContainer ?: Night, onSurface = NightText,
        surfaceVariant = system?.surfaceContainerHighest ?: NightElevated, onSurfaceVariant = system?.onSurfaceVariant ?: NightTextSoft,
        surfaceContainerLowest = Color(0xFF17191D), surfaceContainerLow = Color(0xFF212429),
        surfaceContainer = system?.surfaceContainerHigh ?: NightCard, surfaceContainerHigh = system?.surfaceContainerHighest ?: NightElevated,
        surfaceContainerHighest = Color(0xFF3D4047),
        inverseSurface = NightText, inverseOnSurface = Ink,
        outline = Color(0xFF8F929B), outlineVariant = system?.outlineVariant ?: NightHairline,
        error = errorDark, errorContainer = Color(0xFF93000A), onErrorContainer = Color(0xFFFFDAD6)
    )
}

// Rounder with size: small controls, fields, cards, sheets. Buttons are full pills.
private val PairlyShapes = Shapes(RoundedCornerShape(8.dp), RoundedCornerShape(12.dp), RoundedCornerShape(16.dp), RoundedCornerShape(20.dp), RoundedCornerShape(28.dp))

/** The phone's own font, in Material's proportions with slightly smaller titles. */
private val PairlyTypography: Typography = run {
    fun style(size: Int, line: Int, weight: FontWeight, letter: TextUnit = 0.sp) =
        // Hyphenation keeps long German words ("Zwischenablage") from breaking mid-syllable in tight spots.
        TextStyle(fontFamily = FontFamily.Default, fontWeight = weight, fontSize = size.sp, lineHeight = line.sp, letterSpacing = letter, hyphens = Hyphens.Auto, lineBreak = LineBreak.Paragraph)
    Typography(
        displayLarge = style(40, 48, FontWeight.Normal),
        displayMedium = style(36, 44, FontWeight.Normal),
        displaySmall = style(32, 40, FontWeight.Normal),
        headlineLarge = style(28, 36, FontWeight.Medium),
        headlineMedium = style(24, 32, FontWeight.Medium),
        headlineSmall = style(22, 28, FontWeight.Medium),
        titleLarge = style(20, 26, FontWeight.Medium),
        titleMedium = style(16, 22, FontWeight.Medium),
        titleSmall = style(14, 20, FontWeight.Medium),
        bodyLarge = style(16, 23, FontWeight.Normal),
        bodyMedium = style(14, 20, FontWeight.Normal),
        bodySmall = style(13, 18, FontWeight.Normal),
        labelLarge = style(14, 20, FontWeight.Medium),
        labelMedium = style(12, 16, FontWeight.Medium),
        labelSmall = style(11, 16, FontWeight.Medium)
    )
}

internal fun style(scheme: ColorScheme, dark: Boolean, reduceMotion: Boolean, accent: Accent = Accent.System, systemTone: Color? = null): PairlyStyle {
    val (fill, onFill) = accentFill(accent, systemTone)
    val success = if (dark) Color(0xFF86E0AE) else Color(0xFF12713F)
    val successContainer = if (dark) Color(0xFF1D4A34) else Color(0xFFDDF1E5)
    val warning = if (dark) Color(0xFFF2C46B) else Color(0xFF8A5300)
    val warningContainer = if (dark) Color(0xFF4A3712) else Color(0xFFFFEBC7)
    return PairlyStyle(
        dark = dark, cardRadius = 20.dp,
        cardColor = scheme.surfaceContainer,
        cardBorder = null,
        heroBrush = SolidColor(fill), onHero = onFill,
        buttonColor = fill, onButton = onFill,
        iconContainer = scheme.primaryContainer,
        onIconContainer = scheme.onPrimaryContainer,
        navContainer = scheme.background,
        navBorder = null,
        navActive = scheme.primaryContainer, onNavActive = scheme.onPrimaryContainer,
        navInactive = scheme.onSurfaceVariant,
        success = success, successContainer = successContainer, warning = warning, warningContainer = warningContainer,
        accents = listOf(scheme.primary, scheme.onSurfaceVariant, success, scheme.primaryContainer),
        reduceMotion = reduceMotion
    )
}

@Composable
fun isDark(themeMode: ThemeMode): Boolean = when (themeMode) {
    ThemeMode.Light -> false
    ThemeMode.Dark -> true
    ThemeMode.System -> isSystemInDarkTheme()
}

@Composable
fun PairlyTheme(
    themeMode: ThemeMode = ThemeMode.System,
    accent: Accent = Accent.System,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val dark = isDark(themeMode)
    val reduceMotion = remember(context) {
        runCatching { Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }.getOrDefault(false)
    }
    // Built once per look, so a connection or permission update does not hand every screen new colors.
    val scheme = remember(accent, dark, context) {
        val dynamic = if (accent == Accent.System && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        } else null
        palette(accent, dark, dynamic)
    }
    val pairlyStyle = remember(scheme, dark, reduceMotion, accent) {
        val systemTone = if (accent == Accent.System && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) dynamicLightColorScheme(context).primary else null
        style(scheme, dark, reduceMotion, accent, systemTone)
    }
    CompositionLocalProvider(LocalPairlyStyle provides pairlyStyle) {
        MaterialTheme(colorScheme = scheme, shapes = PairlyShapes, typography = PairlyTypography, content = content)
    }
}
