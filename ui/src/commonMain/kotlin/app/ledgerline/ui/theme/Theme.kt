package app.ledgerline.ui.theme

import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import app.ledgerline.ui.generated.resources.Res
import app.ledgerline.ui.generated.resources.bricolage_600
import app.ledgerline.ui.generated.resources.bricolage_700
import app.ledgerline.ui.generated.resources.bricolage_hero_700
import app.ledgerline.ui.generated.resources.instrument_sans_400
import app.ledgerline.ui.generated.resources.instrument_sans_500
import app.ledgerline.ui.generated.resources.instrument_sans_600
import app.ledgerline.ui.generated.resources.jetbrains_mono_500
import app.ledgerline.ui.generated.resources.jetbrains_mono_600
import app.ledgerline.ui.generated.resources.jetbrains_mono_700
import org.jetbrains.compose.resources.ExperimentalResourceApi
import org.jetbrains.compose.resources.Font

/**
 * Ledgerline's palette (design.md section 1.1): a ledger page in daylight. Warm paper, green-black
 * ink, hairline rules, one lime highlighter stroke for the number that matters, tangerine only when
 * something needs you. Lime and tangerine are never text on paper; use [limeInk] / [tangerineInk].
 */
@Immutable
data class LedgerColors(
    val paper: Color = Color(0xFFF7F7F2),
    val paper2: Color = Color(0xFFEFF0E8),
    val sheet: Color = Color(0xFFFFFFFF),
    val ink: Color = Color(0xFF142019),
    val ink2: Color = Color(0xFF5C6B62),
    val ink3: Color = Color(0xFF7F8C84),
    val rule: Color = Color(0xFFE3E5DC),
    val rule2: Color = Color(0xFFCDD1C4),
    val lime: Color = Color(0xFFC8F25A),
    val limeInk: Color = Color(0xFF3F5A00),
    val credit: Color = Color(0xFF157F4A),
    val tangerine: Color = Color(0xFFFF6A3D),
    val tangerineInk: Color = Color(0xFFB8461C),
)

@Immutable
data class LedgerFonts(val hero: FontFamily, val display: FontFamily, val body: FontFamily, val mono: FontFamily)

/** Type tokens from design.md section 1.3. Amounts, times and counts are mono; words never are. */
@Immutable
data class LedgerType(
    val hero: TextStyle,
    val display: TextStyle,
    val title: TextStyle,
    val subtitle: TextStyle,
    val body: TextStyle,
    val label: TextStyle,
    val caps: TextStyle,
    val numL: TextStyle,
    val num: TextStyle,
    val numS: TextStyle,
)

/** 4dp grid spacing tokens. */
object Space {
    val s1: Dp = 4.dp
    val s2: Dp = 8.dp
    val s3: Dp = 12.dp
    val s4: Dp = 16.dp
    val s5: Dp = 20.dp
    val s6: Dp = 24.dp
    val s8: Dp = 32.dp
    val s10: Dp = 40.dp
    val s12: Dp = 48.dp
    /** Phone side margin. */
    val margin: Dp = 20.dp
}

/** Motion settings; [reduced] turns every animation into an instant change (design.md 1.6). */
@Immutable
data class LedgerMotion(val reduced: Boolean = false)

val LocalLedgerColors = staticCompositionLocalOf { LedgerColors() }
val LocalLedgerType = staticCompositionLocalOf<LedgerType> { error("LedgerTheme not set") }
val LocalLedgerMotion = staticCompositionLocalOf { LedgerMotion() }

object Ledger {
    val colors: LedgerColors @Composable get() = LocalLedgerColors.current
    val type: LedgerType @Composable get() = LocalLedgerType.current
    val motion: LedgerMotion @Composable get() = LocalLedgerMotion.current
}

@OptIn(ExperimentalResourceApi::class)
@Composable
fun ledgerFonts(): LedgerFonts = LedgerFonts(
    hero = FontFamily(Font(Res.font.bricolage_hero_700, FontWeight.Bold)),
    display = FontFamily(
        Font(Res.font.bricolage_600, FontWeight.SemiBold),
        Font(Res.font.bricolage_700, FontWeight.Bold),
    ),
    body = FontFamily(
        Font(Res.font.instrument_sans_400, FontWeight.Normal),
        Font(Res.font.instrument_sans_500, FontWeight.Medium),
        Font(Res.font.instrument_sans_600, FontWeight.SemiBold),
    ),
    mono = FontFamily(
        Font(Res.font.jetbrains_mono_500, FontWeight.Medium),
        Font(Res.font.jetbrains_mono_600, FontWeight.SemiBold),
        Font(Res.font.jetbrains_mono_700, FontWeight.Bold),
    ),
)

fun ledgerType(f: LedgerFonts, c: LedgerColors): LedgerType = LedgerType(
    hero = TextStyle(fontFamily = f.hero, fontWeight = FontWeight.Bold, fontSize = 64.sp, lineHeight = 64.sp, letterSpacing = (-0.02).em, color = c.ink),
    display = TextStyle(fontFamily = f.display, fontWeight = FontWeight.Bold, fontSize = 36.sp, lineHeight = 40.sp, letterSpacing = (-0.015).em, color = c.ink),
    title = TextStyle(fontFamily = f.display, fontWeight = FontWeight.SemiBold, fontSize = 22.sp, lineHeight = 28.sp, letterSpacing = (-0.005).em, color = c.ink),
    subtitle = TextStyle(fontFamily = f.body, fontWeight = FontWeight.SemiBold, fontSize = 17.sp, lineHeight = 24.sp, color = c.ink),
    body = TextStyle(fontFamily = f.body, fontWeight = FontWeight.Normal, fontSize = 15.sp, lineHeight = 22.sp, color = c.ink),
    label = TextStyle(fontFamily = f.body, fontWeight = FontWeight.Medium, fontSize = 13.sp, lineHeight = 18.sp, letterSpacing = 0.01.em, color = c.ink2),
    caps = TextStyle(fontFamily = f.body, fontWeight = FontWeight.SemiBold, fontSize = 11.sp, lineHeight = 14.sp, letterSpacing = 0.08.em, color = c.ink2),
    numL = TextStyle(fontFamily = f.mono, fontWeight = FontWeight.SemiBold, fontSize = 28.sp, lineHeight = 32.sp, letterSpacing = (-0.02).em, color = c.ink),
    num = TextStyle(fontFamily = f.mono, fontWeight = FontWeight.Medium, fontSize = 17.sp, lineHeight = 24.sp, color = c.ink),
    numS = TextStyle(fontFamily = f.mono, fontWeight = FontWeight.Medium, fontSize = 13.sp, lineHeight = 18.sp, color = c.ink2),
)

@Composable
fun LedgerTheme(motion: LedgerMotion = LedgerMotion(), content: @Composable () -> Unit) {
    val colors = LedgerColors()
    val type = ledgerType(ledgerFonts(), colors)
    val scheme = lightColorScheme(
        primary = colors.ink, onPrimary = colors.paper, secondary = colors.credit, tertiary = colors.tangerine,
        background = colors.paper, onBackground = colors.ink, surface = colors.paper, onSurface = colors.ink,
        surfaceVariant = colors.paper2, onSurfaceVariant = colors.ink2, outline = colors.rule2, error = colors.tangerineInk,
    )
    MaterialTheme(colorScheme = scheme) {
        CompositionLocalProvider(
            LocalLedgerColors provides colors,
            LocalLedgerType provides type,
            LocalLedgerMotion provides motion,
            LocalContentColor provides colors.ink,
            LocalTextSelectionColors provides TextSelectionColors(colors.ink, colors.lime),
            content = content,
        )
    }
}
