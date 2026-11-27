package com.cognitivefirewall.android.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/*
 * The app's look: "Swiss x neo-brutalist" with ink accents. The ONE place the app's colours, shapes and type are defined.
 *
 * - Swiss base: cream paper #F7F4EE, ink #111111, Swiss red #E30613 and nothing else; strict left-aligned grid, big
 *   numbers, small uppercase kickers, thin rules between list rows, ~4 dp corners.
 * - Red only for the main (filled) button ([SwissRed], white text 4.88:1) and the key words of the consequence line
 *   ([UnbubbleColors.redText]). Material's `primary` is INK, so radio buttons, switches, tabs and text buttons are never red.
 * - Neo-brutalist mark (3 dp ink border + 5 dp hard offset shadow, [UnbubbleColors.shadow]) ONLY on the reminder card and
 *   the main button (ui/components/Look.kt).
 * - Ink accents, only: the flagged sentence's red marker stroke ([UnbubbleColors.marker]), a few brush-stroke
 *   dividers (screen title, reminder card header) and the bubble mark (logo, empty state, onboarding). No calligraphy fonts.
 * - Dark mode: warm near-black paper #12110F, warm-white ink #F2EEE6, cards #1C1B19; the hard shadow and borders turn
 *   warm-white (the brutalist mark inverted), red text lightens to #FF5A61 for contrast; the button stays #E30613.
 */

/** Swiss red, the main (filled) button in light and dark mode; its text is always pure white (4.88:1). */
val SwissRed = Color(0xFFE30613)

/** Alias of [SwissRed]: the main button colour. */
val PrimaryButtonRed = SwissRed

/**
 * Notification accent colour (setColor: small icon and app name): Swiss red.
 */
const val BRAND_VERMILION_ARGB: Int = 0xFFE30613.toInt()

/** The colour roles Material's scheme has no slot for. */
@Immutable
data class UnbubbleColors(
    /** Page background (cream paper / warm near-black). */
    val paper: Color,
    /** Ink: body text, logo, borders, hard shadows' colour in light mode. */
    val ink: Color,
    /** Swiss red for fills (main button). */
    val red: Color,
    /** Red for the consequence key words (text), at least 4.5:1 on [card] and on [paper]. */
    val redText: Color,
    /** The reminder card's own background (white / dark card). */
    val card: Color,
    /** Quiet surfaces: notices, list highlights. */
    val surface2: Color,
    /** The hard offset shadow and the 3 dp border of the brutalist mark. */
    val shadow: Color,
    /** Hairline rules between rows. */
    val rule: Color,
    /** The marker stroke under the flagged sentence (semi-transparent red; text stays [ink] on top). */
    val marker: Color,
    val text: Color,
    val text2: Color,
    val text3: Color,
)

private val ALight = UnbubbleColors(
    paper = Color(0xFFF7F4EE),
    ink = Color(0xFF111111),
    red = SwissRed,
    // #E30613 is 4.44:1 on the cream paper, 4.88:1 on white: the key words sit on the white card, but a slightly deeper red
    // keeps them above 4.5:1 anywhere (5.3:1 on paper) and reads as the same red.
    redText = Color(0xFFCC0511),
    card = Color(0xFFFFFFFF),
    surface2 = Color(0xFFEFEBE3),
    shadow = Color(0xFF111111),
    rule = Color(0x2E111111),
    marker = Color(0x66E30613),
    text = Color(0xFF111111),
    text2 = Color(0xFF3B3834),
    text3 = Color(0xFF5C5852),
)

private val ADark = UnbubbleColors(
    paper = Color(0xFF12110F),
    ink = Color(0xFFF2EEE6),
    red = SwissRed,
    redText = Color(0xFFFF5A61),
    card = Color(0xFF1C1B19),
    surface2 = Color(0xFF24221F),
    shadow = Color(0xFFF2EEE6),
    rule = Color(0x33F2EEE6),
    marker = Color(0x8CE30613),
    text = Color(0xFFF2EEE6),
    text2 = Color(0xFFCFC9BF),
    text3 = Color(0xFFA9A398),
)

val LocalUnbubbleColors = staticCompositionLocalOf { ALight }

private fun scheme(c: UnbubbleColors, dark: Boolean) = if (dark) {
    darkColorScheme(
        primary = c.ink, onPrimary = c.paper,
        primaryContainer = c.surface2, onPrimaryContainer = c.text,
        secondary = c.text2, onSecondary = c.paper,
        secondaryContainer = c.surface2, onSecondaryContainer = c.text,
        tertiaryContainer = c.surface2, onTertiaryContainer = c.text,
        background = c.paper, onBackground = c.text,
        surface = c.paper, onSurface = c.text,
        surfaceVariant = c.card, onSurfaceVariant = c.text2,
        surfaceContainer = c.card, surfaceContainerLow = c.card, surfaceContainerHigh = c.card, surfaceContainerHighest = c.card,
        surfaceContainerLowest = c.card,
        outline = c.text3, outlineVariant = c.rule,
        error = Color(0xFFFF8A80), errorContainer = Color(0xFF5C1D14), onErrorContainer = Color(0xFFF2EEE6),
    )
} else {
    lightColorScheme(
        primary = c.ink, onPrimary = c.paper,
        primaryContainer = c.surface2, onPrimaryContainer = c.text,
        secondary = c.text2, onSecondary = c.paper,
        secondaryContainer = c.surface2, onSecondaryContainer = c.text,
        tertiaryContainer = c.surface2, onTertiaryContainer = c.text,
        background = c.paper, onBackground = c.text,
        surface = c.paper, onSurface = c.text,
        surfaceVariant = c.card, onSurfaceVariant = c.text2,
        surfaceContainer = c.card, surfaceContainerLow = c.card, surfaceContainerHigh = c.card, surfaceContainerHighest = c.card,
        surfaceContainerLowest = c.card,
        outline = c.text3, outlineVariant = c.rule,
        error = Color(0xFFB3261E), errorContainer = Color(0xFFF9DEDA), onErrorContainer = Color(0xFF410E0B),
    )
}

/** Corners: about 4 dp everywhere (dialogs 6). Buttons are not covered by Shapes: ui/components sets them. */
val ACorner = RoundedCornerShape(4.dp)
private val AShapes = Shapes(
    extraSmall = RoundedCornerShape(2.dp),
    small = ACorner,
    medium = ACorner,
    large = ACorner,
    extraLarge = RoundedCornerShape(6.dp),
)

/**
 * Type: the system sans-serif (Roboto / Noto Sans CJK), a strong size hierarchy: heavy titles with slightly tight
 * tracking, bold titles, plain body. All sizes are sp, so the system font scale applies (layouts scroll at 200%).
 */
private val ATypography = Typography().let { t ->
    t.copy(
        displayLarge = t.displayLarge.copy(fontWeight = FontWeight.Black, fontSize = 64.sp, lineHeight = 60.sp, letterSpacing = (-2).sp),
        headlineLarge = t.headlineLarge.copy(fontWeight = FontWeight.Black, letterSpacing = (-0.5).sp),
        headlineMedium = t.headlineMedium.copy(fontWeight = FontWeight.Black, letterSpacing = (-0.5).sp),
        headlineSmall = t.headlineSmall.copy(fontWeight = FontWeight.Black, fontSize = 26.sp, lineHeight = 32.sp, letterSpacing = (-0.5).sp),
        titleLarge = t.titleLarge.copy(fontWeight = FontWeight.ExtraBold),
        titleMedium = t.titleMedium.copy(fontWeight = FontWeight.Bold),
        titleSmall = t.titleSmall.copy(fontWeight = FontWeight.Bold),
        labelLarge = t.labelLarge.copy(fontWeight = FontWeight.Bold),
    )
}

/** The small uppercase kicker above a block (11 sp, extra bold, tracked). Callers upper-case Latin text themselves. */
val KickerStyle = TextStyle(fontSize = 11.sp, lineHeight = 15.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.2.sp)

/** Material 3 with the app's palette, corners and type. */
@Composable
fun CfTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val colors = if (dark) ADark else ALight
    CompositionLocalProvider(LocalUnbubbleColors provides colors) {
        MaterialTheme(colorScheme = scheme(colors, dark), shapes = AShapes, typography = ATypography, content = content)
    }
}
