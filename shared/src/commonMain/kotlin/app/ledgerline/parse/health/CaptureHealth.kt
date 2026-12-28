package app.ledgerline.parse.health

import app.ledgerline.core.Source
import app.ledgerline.parse.screen.IgnoreReason
import app.ledgerline.parse.screen.ScreenResult
import app.ledgerline.parse.text.TextResult
import kotlinx.serialization.Serializable

/** What happened to one capture attempt, as the health monitor counts it. */
enum class Outcome {
    /** Evidence produced by the rule/template's own patterns. */
    MATCHED,
    /** Evidence produced only because the generic fallback stepped in for an app rule. */
    RESCUED,
    /** Markers said "result screen" (or sender/subject fit) but the fields could not be read. */
    EXTRACTION_FAILED,
    /** Turned away on purpose (OTP, request, promo, upcoming). Healthy. */
    REJECTED,
    /** Not a payment screen/message. Healthy, but proves the source is alive. */
    IGNORED,
}

@Serializable
data class RuleStats(
    val matched: Int = 0,
    val rescued: Int = 0,
    val failed: Int = 0,
    /** Outcomes of the last [WINDOW] attempts that saw markers, newest last: M, R or F. */
    val recent: String = "",
    val lastMatchAt: Long? = null,
    val lastFailAt: Long? = null,
) {
    val attempts: Int get() = matched + rescued + failed

    /** Share of marker-bearing attempts that the rule itself parsed. */
    val matchRate: Double get() = if (attempts == 0) 1.0 else matched.toDouble() / attempts

    companion object { const val WINDOW = 10 }
}

@Serializable
data class SourceStats(val lastSeenAt: Long? = null, val lastEvidenceAt: Long? = null, val events: Int = 0, val evidence: Int = 0)

/**
 * Health of every capture source, kept as one serializable value (CaptureStateStore persists it).
 * All functions return a new state; nothing here touches Android.
 */
@Serializable
data class HealthState(
    val sources: Map<String, SourceStats> = emptyMap(),
    val rules: Map<String, RuleStats> = emptyMap(),
    val v: Int = 1,
) {
    fun record(source: Source, ruleId: String?, outcome: Outcome, at: Long): HealthState {
        val s = sources[source.name] ?: SourceStats()
        val gotEvidence = outcome == Outcome.MATCHED || outcome == Outcome.RESCUED
        val newSource = s.copy(
            lastSeenAt = at, events = s.events + 1,
            evidence = s.evidence + if (gotEvidence) 1 else 0,
            lastEvidenceAt = if (gotEvidence) at else s.lastEvidenceAt,
        )
        val newRules = if (ruleId == null || outcome == Outcome.REJECTED || outcome == Outcome.IGNORED) rules else {
            val r = rules[ruleId] ?: RuleStats()
            val code = when (outcome) { Outcome.MATCHED -> 'M'; Outcome.RESCUED -> 'R'; else -> 'F' }
            val updated = when (outcome) {
                Outcome.MATCHED -> r.copy(matched = r.matched + 1, lastMatchAt = at)
                Outcome.RESCUED -> r.copy(rescued = r.rescued + 1, lastFailAt = at)
                else -> r.copy(failed = r.failed + 1, lastFailAt = at)
            }.let { it.copy(recent = (it.recent + code).takeLast(RuleStats.WINDOW)) }
            rules + (ruleId to updated)
        }
        return copy(sources = sources + (source.name to newSource), rules = newRules)
    }

    fun recordScreen(result: ScreenResult, at: Long): HealthState = when (result) {
        is ScreenResult.Matched ->
            if (result.rescuedFrom != null) record(Source.ACCESSIBILITY, result.rescuedFrom, Outcome.RESCUED, at)
            else record(Source.ACCESSIBILITY, result.ruleId, Outcome.MATCHED, at)
        is ScreenResult.ExtractionFailed -> record(Source.ACCESSIBILITY, result.ruleId, Outcome.EXTRACTION_FAILED, at)
        is ScreenResult.Ignored -> record(Source.ACCESSIBILITY, null, if (result.reason == IgnoreReason.SENSITIVE_SCREEN) Outcome.REJECTED else Outcome.IGNORED, at)
    }

    fun recordText(source: Source, result: TextResult, at: Long): HealthState = when (result) {
        is TextResult.Matched -> record(source, result.templateId, Outcome.MATCHED, at)
        is TextResult.Unparsed -> record(source, result.templateId, Outcome.EXTRACTION_FAILED, at)
        is TextResult.Rejected -> record(source, result.templateId, Outcome.REJECTED, at)
        TextResult.NoTemplate -> record(source, null, Outcome.IGNORED, at)
    }

    fun report(now: Long, staleAfterMs: Long = DEFAULT_STALE_MS): HealthReport {
        val suspects = rules.filter { (_, r) -> layoutChanged(r) }.keys.sorted()
        val stale = Source.entries.filter { it != Source.MANUAL && it != Source.ACCOUNT_AGGREGATOR }
            .filter { src -> sources[src.name]?.lastSeenAt?.let { now - it > staleAfterMs } ?: true }
        return HealthReport(
            lastSeen = sources.mapValues { it.value.lastSeenAt },
            matchRate = rules.mapValues { it.value.matchRate },
            layoutChanged = suspects,
            staleSources = stale.map { it.name },
        )
    }

    companion object {
        const val DEFAULT_STALE_MS = 3L * 86_400_000L

        /**
         * "Layout changed?": among the last attempts that showed result markers, at least two
         * were not parsed by the rule itself and they are half or more of the window, or the last
         * three in a row were misses. One odd screen is not enough to raise it.
         */
        fun layoutChanged(r: RuleStats): Boolean {
            val misses = r.recent.count { it != 'M' }
            return (misses >= 2 && misses * 2 >= r.recent.length) || r.recent.takeLast(3).let { it.length == 3 && 'M' !in it }
        }
    }
}

@Serializable
data class HealthReport(
    val lastSeen: Map<String, Long?>,
    val matchRate: Map<String, Double>,
    /** Rule/template ids whose app or bank probably changed its layout or wording. */
    val layoutChanged: List<String>,
    /** Sources with nothing seen for a while (permission revoked? service killed?). */
    val staleSources: List<String>,
)
