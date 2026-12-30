package app.ledgerline.capture.tile

import app.ledgerline.parse.common.IstTime

/** Tile wording, kept Android-free so it is unit tested. */
data class TileText(val active: Boolean, val label: String, val subtitle: String) {
    companion object {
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
