package app.ledgerline.capture.tile

import app.ledgerline.parse.common.IstTime

/** Tile wording, kept Android-free so it is unit tested. */
data class TileText(val active: Boolean, val label: String, val subtitle: String) {
    companion object {
        /** The bank mode tile; active while screen reading is off. */
        fun bank(readingOn: Boolean, canSwitch: Boolean): TileText = when {
            readingOn -> TileText(false, "Bank mode", "Off")
            canSwitch -> TileText(true, "Bank mode on", "Tap to read screens again")
            else -> TileText(true, "Bank mode on", "Tap, then turn Ledgerline on")
        }

        fun of(paused: Boolean, pausedUntil: Long?, today: Int): TileText {
            val counted = if (today == 1) "1 today" else "$today today"
            return if (paused && pausedUntil != null) {
                TileText(false, "Ledgerline paused", "Until " + IstTime.format(pausedUntil).substring(11) + " · " + counted)
            } else {
                TileText(true, "Ledgerline", "Capturing · $counted")
            }
        }
    }
}
