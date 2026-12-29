package app.ledgerline.ui.theme

import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontWeight

internal actual fun ledgerFont(file: LedgerFontFile, weight: FontWeight): Font =
    androidx.compose.ui.text.platform.Font(resource = "font/${file.fileName}.ttf", weight = weight)
