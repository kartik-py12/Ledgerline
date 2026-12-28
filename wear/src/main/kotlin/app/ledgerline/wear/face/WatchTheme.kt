package app.ledgerline.wear.face

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import app.ledgerline.wear.logic.WatchTokens

/*
 * The `face` package holds the watch's drawing code in plain Compose (foundation + ui only), so the
 * same composables run inside the Wear OS app and in the desktop preview renderer (:wearPreview).
 * Nothing here may import android.*, androidx.wear.* or R: the preview build would fail.
 */

/** Font families; each platform supplies its own (Android: res/font, desktop: TTF files). */
@Immutable
data class WatchFonts(
    val display: FontFamily = FontFamily.SansSerif,
    val body: FontFamily = FontFamily.SansSerif,
    val mono: FontFamily = FontFamily.Monospace,
)

val LocalWatchFonts = staticCompositionLocalOf { WatchFonts() }

/** True in ambient (always-on) mode: outlines only, no lime fills (design.md §1.2). */
val LocalAmbient = staticCompositionLocalOf { false }

object WatchColors {
    val Night = Color(WatchTokens.NIGHT)
    val Night2 = Color(WatchTokens.NIGHT2)
    val NightRule = Color(WatchTokens.NIGHT_RULE)
    val Paper = Color(WatchTokens.PAPER_TEXT)
    val Paper2 = Color(WatchTokens.PAPER_TEXT2)
    val Lime = Color(WatchTokens.LIME)
    val Credit = Color(WatchTokens.CREDIT_N)
    val Tangerine = Color(WatchTokens.TANGERINE_N)
    val Ink = Color(WatchTokens.INK)
}

/** Watch type scale (design.md §1.3 "Watch scale"). */
object WatchType {
    @Composable
    private fun f() = LocalWatchFonts.current

    @Composable
    fun hero(color: Color = WatchColors.Paper) = TextStyle(
        fontFamily = f().display, fontWeight = FontWeight.Bold, fontSize = WatchTokens.W_HERO_SP.sp,
        lineHeight = WatchTokens.W_HERO_SP.sp, letterSpacing = (-0.02).em, color = color, textAlign = TextAlign.Center,
    )

    @Composable
    fun title(color: Color = WatchColors.Paper) = TextStyle(
        fontFamily = f().display, fontWeight = FontWeight.SemiBold, fontSize = WatchTokens.W_TITLE_SP.sp,
        lineHeight = 22.sp, letterSpacing = (-0.005).em, color = color,
    )

    @Composable
    fun body(color: Color = WatchColors.Paper) = TextStyle(
        fontFamily = f().body, fontWeight = FontWeight.Medium, fontSize = WatchTokens.W_BODY_SP.sp, lineHeight = 19.sp, color = color,
    )

    @Composable
    fun label(color: Color = WatchColors.Paper2) = TextStyle(
        fontFamily = f().body, fontWeight = FontWeight.SemiBold, fontSize = WatchTokens.W_LABEL_SP.sp, lineHeight = 15.sp,
        letterSpacing = 0.01.em, color = color,
    )

    @Composable
    fun caps(color: Color = WatchColors.Paper2) = label(color).copy(letterSpacing = 0.08.em, fontSize = 11.sp)

    @Composable
    fun num(color: Color = WatchColors.Paper) = TextStyle(
        fontFamily = f().mono, fontWeight = FontWeight.SemiBold, fontSize = WatchTokens.W_NUM_SP.sp, lineHeight = 20.sp, color = color,
    )

    @Composable
    fun numS(color: Color = WatchColors.Paper2) = TextStyle(
        fontFamily = f().mono, fontWeight = FontWeight.Medium, fontSize = WatchTokens.W_NUM_S_SP.sp, lineHeight = 15.sp, color = color,
    )
}
