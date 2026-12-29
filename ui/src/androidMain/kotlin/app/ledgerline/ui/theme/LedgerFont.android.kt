package app.ledgerline.ui.theme

import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontWeight
import app.ledgerline.ui.R

internal actual fun ledgerFont(file: LedgerFontFile, weight: FontWeight): Font = Font(resId(file), weight)

private fun resId(file: LedgerFontFile): Int = when (file) {
    LedgerFontFile.BRICOLAGE_HERO_700 -> R.font.bricolage_hero_700
    LedgerFontFile.BRICOLAGE_600 -> R.font.bricolage_600
    LedgerFontFile.BRICOLAGE_700 -> R.font.bricolage_700
    LedgerFontFile.INSTRUMENT_SANS_400 -> R.font.instrument_sans_400
    LedgerFontFile.INSTRUMENT_SANS_500 -> R.font.instrument_sans_500
    LedgerFontFile.INSTRUMENT_SANS_600 -> R.font.instrument_sans_600
    LedgerFontFile.JETBRAINS_MONO_500 -> R.font.jetbrains_mono_500
    LedgerFontFile.JETBRAINS_MONO_600 -> R.font.jetbrains_mono_600
    LedgerFontFile.JETBRAINS_MONO_700 -> R.font.jetbrains_mono_700
}
