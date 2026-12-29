package app.ledgerline.ui.theme

import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontWeight

/**
 * The bundled font files (ui/fonts/res/font). Android loads them as R.font resources, desktop from the
 * classpath, so the enum is the one list both sides map from. [fileName] is the file without ".ttf",
 * which is also the Android resource name.
 */
enum class LedgerFontFile {
    BRICOLAGE_HERO_700,
    BRICOLAGE_600,
    BRICOLAGE_700,
    INSTRUMENT_SANS_400,
    INSTRUMENT_SANS_500,
    INSTRUMENT_SANS_600,
    JETBRAINS_MONO_500,
    JETBRAINS_MONO_600,
    JETBRAINS_MONO_700;

    val fileName: String get() = name.lowercase()
}

/** A Compose [Font] for one bundled file at the given weight. */
internal expect fun ledgerFont(file: LedgerFontFile, weight: FontWeight): Font
