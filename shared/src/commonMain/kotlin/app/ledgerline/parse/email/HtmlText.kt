package app.ledgerline.parse.email

/**
 * Minimal HTML to text for bank alert emails: drops head/script/style, turns block tags into
 * line breaks and cells into spaces, strips tags and decodes the common entities. Not a general
 * HTML parser; alert mails are simple tables.
 */
object HtmlText {
    private val dropBlocks = Regex("""<(head|script|style|title)\b[^>]*>.*?</\1\s*>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val comments = Regex("""<!--.*?-->""", RegexOption.DOT_MATCHES_ALL)
    private val lineBreaks = Regex("""<\s*(?:br|/p|/div|/tr|/li|/h[1-6]|/table)\b[^>]*>""", RegexOption.IGNORE_CASE)
    private val cells = Regex("""<\s*/?\s*(?:td|th)\b[^>]*>""", RegexOption.IGNORE_CASE)
    private val tags = Regex("""<[^>]+>""")
    private val numericEntity = Regex("""&#(x[0-9a-fA-F]+|[0-9]+);""")
    private val named = mapOf(
        "&nbsp;" to " ", "&amp;" to "&", "&lt;" to "<", "&gt;" to ">", "&quot;" to "\"", "&#39;" to "'", "&apos;" to "'",
        "&rsquo;" to "'", "&lsquo;" to "'", "&ldquo;" to "\"", "&rdquo;" to "\"", "&ndash;" to "-", "&mdash;" to "-", "&bull;" to "•", "&rupee;" to "₹",
    )

    fun toPlain(html: String?): String {
        if (html.isNullOrBlank()) return ""
        var s: String = html
        s = comments.replace(s, " ")
        s = dropBlocks.replace(s, " ")
        s = lineBreaks.replace(s, "\n")
        s = cells.replace(s, " ")
        s = tags.replace(s, " ")
        s = numericEntity.replace(s) { m ->
            val v = m.groupValues[1]
            val code = if (v.startsWith("x") || v.startsWith("X")) v.substring(1).toIntOrNull(16) else v.toIntOrNull()
            if (code == null || code !in 1..0xFFFF) " " else code.toChar().toString()
        }
        for ((k, v) in named) s = s.replace(k, v, ignoreCase = true)
        return s.lines().map { it.replace(Regex("""[ \t\u00A0]+"""), " ").trim() }.filter { it.isNotEmpty() }.joinToString("\n")
    }
}
