package app.ledgerline.parse.email

import app.ledgerline.parse.text.TextChannel
import app.ledgerline.parse.text.TextMessage
import app.ledgerline.parse.text.TextResult
import app.ledgerline.parse.text.TextTemplateEngine

/** An email reduced to what the parser needs. [id] is the Gmail message id (the sourceRef). */
data class EmailMessage(
    val id: String,
    val from: String,
    val subject: String,
    val bodyText: String? = null,
    val bodyHtml: String? = null,
    /** Gmail internalDate (epoch millis): when Gmail received it. */
    val internalDate: Long,
    val seenAt: Long = internalDate,
)

class EmailParser(val engine: TextTemplateEngine = TextTemplateEngine.fromJson(BundledEmailTemplates.all)) {
    fun parse(m: EmailMessage): TextResult {
        val body = m.bodyText?.takeIf { it.isNotBlank() } ?: HtmlText.toPlain(m.bodyHtml)
        if (body.isBlank()) return TextResult.NoTemplate
        return engine.parse(TextMessage(TextChannel.EMAIL, null, m.from, m.subject, body, m.id, m.internalDate, m.seenAt))
    }
}
