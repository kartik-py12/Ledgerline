package app.ledgerline.parse

import app.ledgerline.core.DOUBT_MARK
import app.ledgerline.core.Evidence

/**
 * What every parser hands to the capture layer: the Evidence plus how sure the parser is.
 *
 * Evidence (core contract) has no confidence field, so the parser's own confidence travels next
 * to it. A generic fallback rule reports a lower value (0.5-0.6) than an app-specific rule
 * (0.85-0.95); the matcher can use it to send low-confidence captures to review.
 *
 * [parserId] is the rule or template id; Evidence.parserVersion is "<channel>/<id>@<version>".
 */
data class ParsedEvidence(val evidence: Evidence, val confidence: Double, val parserId: String)

/** parserVersion strings: stable, greppable, versioned per rule. */
object ParserVersion {
    fun screen(ruleId: String, version: Int) = "a11y/$ruleId@$version"
    fun notification(templateId: String, version: Int) = "notif/$templateId@$version"
    fun email(templateId: String, version: Int) = "gmail/$templateId@$version"
    /** Read by the AI reader on the Mac ([app.ledgerline.parse.reader]); a doubtful reading carries the core's mark. */
    fun reader(app: String, version: Int, sure: Boolean) = "reader/$app@$version" + if (sure) "" else DOUBT_MARK
}
