package app.ledgerline.parse.screen.rules

/**
 * Rule JSON shipped with the app. Rules are data: [app.ledgerline.parse.screen.RuleEngine]
 * decodes these strings at runtime, and the capture layer can add or replace rules with JSON
 * read from app storage (see RuleEngine.withOverrides) when an app changes its layout.
 * YONO SBI has no rule on purpose: it refuses to run while an accessibility service is on, and SBI's alert mails and SMS cover the same payments.
 * Order matters only for the generic rule, which always runs last.
 */
object BundledScreenRules {
    val all: List<String> = listOf(SLICE_RULE, PAYTM_RULE, PHONEPE_RULE, GPAY_RULE, BHIM_RULE, GENERIC_UPI_RULE)
}
