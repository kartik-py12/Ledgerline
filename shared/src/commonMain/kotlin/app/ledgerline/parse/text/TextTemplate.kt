package app.ledgerline.parse.text

import kotlinx.serialization.Serializable

/** Which channel a template reads. */
enum class TextChannel { NOTIFICATION, EMAIL }

/**
 * A data-driven template for one kind of text message (a notification or an alert email).
 * Rules are JSON (see parse/README.md); they are decoded at runtime by [TextTemplateEngine].
 *
 * Matching: [packages] (notification only; "@sms" stands for every known SMS app, empty = any)
 * → [senders] (regex on the SMS sender / notification title / email From; empty = any)
 * → [subjects] (email only; empty = any) → the first of [patterns] that matches the body.
 *
 * Patterns use named groups: amount (required), payee, vpa, utr, account, time, dir.
 * `dir` lets one template carry both directions: a value matching [creditWords] makes it CREDIT.
 */
@Serializable
data class TextTemplate(
    val id: String,
    val app: String,
    val version: Int,
    val channel: String,
    val confidence: Double = 0.85,
    val packages: List<String> = emptyList(),
    val senders: List<String> = emptyList(),
    val subjects: List<String> = emptyList(),
    val patterns: List<String>,
    val direction: String = "DEBIT",
    /**
     * Fixed status for every match, e.g. "REVERSED" for a reversal notice (which is about a debit
     * even though money comes back). Null: CONFIRMED, or FAILED when the text says so.
     */
    val status: String? = null,
    val creditWords: String = "credit|credited|received|cr\\b",
    /** Template-specific "this is not a transaction" regexes (in addition to the global ones). */
    val rejectIf: List<String> = emptyList(),
    val accountDefault: String? = null,
    /** Statements: every match in the body is its own Evidence. */
    val multi: Boolean = false,
    /** Besides amount: at least one of these must be found (empty = amount alone is enough). */
    val identityFields: List<String> = emptyList(),
    val fixtures: List<TextFixture> = emptyList(),
)

/** A message as the parsers see it. [ref] is the stable source id (Gmail id, or a notification fingerprint). */
@Serializable
data class TextFixtureInput(
    val packageName: String? = null,
    val sender: String? = null,
    val subject: String? = null,
    val body: String,
)

@Serializable
data class TextFixture(
    val name: String,
    val input: TextFixtureInput,
    val expect: app.ledgerline.parse.screen.FixtureExpect,
    /** For multi templates: how many Evidence rows are expected (expect then describes the first). */
    val count: Int? = null,
)
