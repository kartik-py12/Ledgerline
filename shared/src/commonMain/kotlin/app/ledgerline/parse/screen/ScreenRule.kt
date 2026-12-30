package app.ledgerline.parse.screen

import kotlinx.serialization.Serializable

/**
 * A data-driven rule for one app's payment result screen. See docs in
 * shared/src/commonMain/kotlin/app/ledgerline/parse/README.md for the format.
 *
 * Marker lists are regexes matched case-insensitively against the flattened screen text.
 * Evaluation order: [excludeMarkers] (not a result screen) → [failureMarkers] (FAILED) →
 * [pendingMarkers] (PENDING) → [successMarkers] (CONFIRMED). No marker → not this screen.
 */
@Serializable
data class ScreenRule(
    val id: String,
    val app: String,
    /** Android package names this rule applies to; ["*"] for the generic fallback. */
    val packages: List<String>,
    val version: Int,
    val confidence: Double = 0.85,
    val successMarkers: List<String>,
    val failureMarkers: List<String> = emptyList(),
    val pendingMarkers: List<String> = emptyList(),
    /** If any matches, the money came in (CREDIT); otherwise the rule's [direction]. */
    val creditMarkers: List<String> = emptyList(),
    val excludeMarkers: List<String> = emptyList(),
    /** Every one of these must also match (context that a status word alone does not give). */
    val requireAll: List<String> = emptyList(),
    val direction: String = "DEBIT",
    /** Used when no account is shown (e.g. "Slice" for the Slice app). */
    val accountDefault: String? = null,
    val fields: FieldSpecs = FieldSpecs(),
    /** Besides amount: at least one of these must be found for a CONFIRMED/PENDING match. */
    val identityFields: List<String> = listOf("payee", "utr", "vpa"),
    val fixtures: List<ScreenFixture> = emptyList(),
)

/** Extractors per field, tried in order; the first non-empty valid value wins. */
@Serializable
data class FieldSpecs(
    val amount: List<Extractor> = emptyList(),
    val payee: List<Extractor> = emptyList(),
    val vpa: List<Extractor> = emptyList(),
    val utr: List<Extractor> = emptyList(),
    val account: List<Extractor> = emptyList(),
    val time: List<Extractor> = emptyList(),
)

/**
 * One way to find a value:
 * - [viewId]: nodes whose viewIdResourceName ends with this suffix (e.g. "tv_amount");
 * - [afterLabel]: the node [offset] lines after a node matching this regex; when the label node
 *   itself holds more text after the label ("UTR: 123…"), that remainder is used;
 * - [regex]: applied to the node text found above, or to the whole screen text when neither
 *   [viewId] nor [afterLabel] is set. Group 1 is the value (whole match if no group).
 */
@Serializable
data class Extractor(
    val viewId: String? = null,
    val afterLabel: String? = null,
    val regex: String? = null,
    val offset: Int = 1,
)

@Serializable
data class ScreenFixture(
    val name: String,
    /** Defaults to the rule's first package. */
    val packageName: String? = null,
    val root: ScreenNode,
    val expect: FixtureExpect,
)

/**
 * outcome: MATCH | NO_MATCH | EXTRACTION_FAILED. For MATCH every non-null field must equal the
 * parsed value; occurredAt is "YYYY-MM-DDTHH:MM" IST or "SEEN" for "time not shown, used seenAt".
 * For text fixtures, NO_MATCH also covers Rejected results.
 */
@Serializable
data class FixtureExpect(
    val outcome: String,
    val status: String? = null,
    val direction: String? = null,
    val amountPaise: Long? = null,
    val payee: String? = null,
    val vpa: String? = null,
    val utr: String? = null,
    val account: String? = null,
    val occurredAt: String? = null,
    val ruleId: String? = null,
    val reason: String? = null,
)
