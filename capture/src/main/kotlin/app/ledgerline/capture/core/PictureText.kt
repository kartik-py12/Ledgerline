package app.ledgerline.capture.core

/** One recognised line of a picture, with its box in pixels. */
data class PictureLine(val text: String, val left: Int, val top: Int, val right: Int, val bottom: Int)

/**
 * Puts recognised lines back into reading order: rows from top to bottom, and within a row from
 * left to right, so a label and the amount at the other end of its row stay together.
 */
object PictureText {
    fun join(lines: List<PictureLine>): String {
        val rows = ArrayList<MutableList<PictureLine>>()
        for (l in lines.filter { it.text.isNotBlank() }.sortedBy { it.top + it.bottom }) {
            val mid = (l.top + l.bottom) / 2
            val row = rows.lastOrNull()?.takeIf { r -> r.all { mid in it.top..it.bottom || (it.top + it.bottom) / 2 in l.top..l.bottom } }
            if (row != null) row += l else rows += mutableListOf(l)
        }
        return rows.joinToString("\n") { r -> r.sortedBy { it.left }.joinToString(" ") { it.text.trim() } }
    }
}
