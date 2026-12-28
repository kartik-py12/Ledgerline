package app.ledgerline.parse.screen

import app.ledgerline.core.Direction
import app.ledgerline.core.Evidence
import app.ledgerline.core.Source
import app.ledgerline.core.TxnStatus
import app.ledgerline.parse.ParsedEvidence
import app.ledgerline.parse.ParserVersion
import app.ledgerline.parse.common.AccountHint
import app.ledgerline.parse.common.Fingerprint
import app.ledgerline.parse.common.IstTime
import app.ledgerline.parse.common.Money
import app.ledgerline.parse.common.Patterns
import app.ledgerline.parse.common.Redactor
import app.ledgerline.parse.common.TextNorm
import app.ledgerline.parse.screen.rules.BundledScreenRules
import kotlinx.serialization.json.Json

enum class IgnoreReason { NO_RULE, NO_MARKERS, EXCLUDED, SENSITIVE_SCREEN }

sealed interface ScreenResult {
    /**
     * A payment result was read. [rescuedFrom] is set when the generic fallback matched on a
     * package that has its own rule: the app's own rule missed, so its layout may have changed.
     * [dedupeKey] has no time component; the service uses it to drop re-reads of the same screen.
     */
    data class Matched(val parsed: ParsedEvidence, val ruleId: String, val rescuedFrom: String? = null, val dedupeKey: String) : ScreenResult

    /** Markers say "this is a result screen" but required fields could not be read. */
    data class ExtractionFailed(val ruleId: String, val status: TxnStatus, val missing: List<String>) : ScreenResult

    data class Ignored(val reason: IgnoreReason, val ruleId: String? = null) : ScreenResult
}

/** Loads every ScreenRule and turns a screen into Evidence (or explains why not). */
class RuleEngine(rules: List<ScreenRule>) {
    private val compiled: List<CompiledRule> = rules.map(::CompiledRule)
    private val byPackage: Map<String, List<CompiledRule>> =
        compiled.filter { "*" !in it.rule.packages }.flatMap { r -> r.rule.packages.map { it to r } }
            .groupBy({ it.first }, { it.second })
    private val generic: List<CompiledRule> = compiled.filter { "*" in it.rule.packages }

    val rules: List<ScreenRule> get() = compiled.map { it.rule }

    /** Packages that have an app-specific rule: the accessibility allowlist. */
    val packages: Set<String> = byPackage.keys

    fun evaluate(packageName: String, root: ScreenNode, seenAt: Long): ScreenResult {
        val snap = ScreenSnapshot.of(root)
        if (snap.hadPasswordNode || SENSITIVE.containsMatchIn(snap.text)) return ScreenResult.Ignored(IgnoreReason.SENSITIVE_SCREEN)
        val specific = byPackage[packageName].orEmpty()
        var failure: ScreenResult.ExtractionFailed? = null
        for (r in specific) {
            when (val res = r.apply(packageName, snap, seenAt)) {
                is ScreenResult.Matched -> return res
                is ScreenResult.ExtractionFailed -> if (failure == null) failure = res
                is ScreenResult.Ignored -> if (res.reason == IgnoreReason.EXCLUDED) return res
            }
        }
        for (g in generic) {
            val res = g.apply(packageName, snap, seenAt)
            if (res is ScreenResult.Matched) return res.copy(rescuedFrom = failure?.ruleId ?: specific.firstOrNull()?.rule?.id)
            if (res is ScreenResult.Ignored && res.reason == IgnoreReason.EXCLUDED && specific.isEmpty()) return res
        }
        return failure ?: ScreenResult.Ignored(if (specific.isEmpty() && generic.isEmpty()) IgnoreReason.NO_RULE else IgnoreReason.NO_MARKERS)
    }

    fun parse(packageName: String, root: ScreenNode, seenAt: Long): Evidence? =
        (evaluate(packageName, root, seenAt) as? ScreenResult.Matched)?.parsed?.evidence

    /** Runs every rule's embedded fixtures; an empty list means all pass. */
    fun selfTest(ruleId: String? = null): List<String> =
        compiled.filter { ruleId == null || it.rule.id == ruleId }.flatMap { c -> c.rule.fixtures.mapNotNull { f -> checkFixture(c.rule, f) } }

    private fun checkFixture(rule: ScreenRule, f: ScreenFixture): String? {
        val pkg = f.packageName ?: rule.packages.first()
        val res = evaluate(pkg, f.root, FIXTURE_SEEN_AT)
        val tag = "${rule.id}/${f.name}"
        val e = f.expect
        return when (e.outcome) {
            "NO_MATCH" -> if (res is ScreenResult.Matched) "$tag: expected no match, got ${res.parsed.evidence}" else null
            "EXTRACTION_FAILED" -> if (res !is ScreenResult.ExtractionFailed) "$tag: expected extraction failure, got $res" else null
            "MATCH" -> {
                if (res !is ScreenResult.Matched) return "$tag: expected match, got $res"
                val ev = res.parsed.evidence
                val errs = buildList {
                    fun chk(name: String, want: Any?, got: Any?) { if (want != null && want != got) add("$name want=$want got=$got") }
                    chk("status", e.status, ev.status.name)
                    chk("direction", e.direction, ev.direction.name)
                    chk("amountPaise", e.amountPaise, ev.amountPaise)
                    chk("payee", e.payee, ev.counterpartyRaw)
                    chk("vpa", e.vpa, ev.vpa)
                    chk("utr", e.utr, ev.utr)
                    chk("account", e.account, ev.accountHint)
                    chk("ruleId", e.ruleId ?: rule.id, res.ruleId)
                    e.occurredAt?.let { want ->
                        val got = if (ev.occurredAt == FIXTURE_SEEN_AT) "SEEN" else IstTime.format(ev.occurredAt)
                        if (want != got) add("occurredAt want=$want got=$got")
                    }
                }
                if (errs.isEmpty()) null else "$tag: " + errs.joinToString("; ")
            }
            else -> "$tag: unknown outcome ${e.outcome}"
        }
    }

    companion object {
        /** seenAt used by every fixture: 2026-12-28T10:45 IST. */
        val FIXTURE_SEEN_AT: Long = IstTime.parseIso("2026-12-28T10:45")!!

        /** Screens that ask for a secret are never parsed (the parser bails before any rule). */
        val SENSITIVE = Regex(
            """\benter\s+(?:your\s+)?(?:\d[\s-]digit\s+)?(?:UPI\s+)?(?:M?PIN|OTP|passcode|password|CVV)\b|\bENTER\s+\d[\s-]DIGIT\b""",
            RegexOption.IGNORE_CASE,
        )

        val json = Json { ignoreUnknownKeys = true; isLenient = false }

        fun fromJson(ruleJson: List<String>): RuleEngine = RuleEngine(ruleJson.map { json.decodeFromString(ScreenRule.serializer(), it) })

        fun bundled(): RuleEngine = fromJson(BundledScreenRules.all)

        /**
         * Bundled rules plus [overrideJson] (e.g. read from app storage after a layout change).
         * An override with the same id replaces the bundled rule; a new id is added. A rule that
         * fails to decode is reported in [onError] and skipped, so one bad file cannot stop capture.
         */
        fun withOverrides(overrideJson: List<String>, onError: (String, Throwable) -> Unit = { _, _ -> }): RuleEngine {
            val base = BundledScreenRules.all.map { json.decodeFromString(ScreenRule.serializer(), it) }
            val extra = overrideJson.mapNotNull { src ->
                try {
                    json.decodeFromString(ScreenRule.serializer(), src).also { r -> CompiledRule(r).validate() }
                } catch (t: Throwable) {
                    onError(src.take(80), t); null
                }
            }
            val ids = extra.map { it.id }.toSet()
            return RuleEngine(base.filter { it.id !in ids } + extra)
        }
    }
}

private val OPTS = setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE)

private class CompiledRule(val rule: ScreenRule) {
    private fun rx(s: String) = Regex(s, OPTS)
    val success = rule.successMarkers.map(::rx)
    val failure = rule.failureMarkers.map(::rx)
    val pending = rule.pendingMarkers.map(::rx)
    val credit = rule.creditMarkers.map(::rx)
    val exclude = rule.excludeMarkers.map(::rx)
    val requireAll = rule.requireAll.map(::rx)
    private val extractorRegex = HashMap<String, Regex>()

    /** Compiles every extractor regex now, so a bad override fails at load, not mid-capture. */
    fun validate() {
        val f = rule.fields
        (f.amount + f.payee + f.vpa + f.utr + f.account + f.time).forEach { ex ->
            ex.regex?.let { require(Regex(it, OPTS).pattern.isNotEmpty()) }
            ex.afterLabel?.let { require(Regex(it, OPTS).pattern.isNotEmpty()) }
        }
    }
    private val labelRegex = HashMap<String, Regex>()

    fun apply(pkg: String, snap: ScreenSnapshot, seenAt: Long): ScreenResult {
        val text = snap.text
        if (exclude.any { it.containsMatchIn(text) }) return ScreenResult.Ignored(IgnoreReason.EXCLUDED, rule.id)
        if (requireAll.any { !it.containsMatchIn(text) }) return ScreenResult.Ignored(IgnoreReason.NO_MARKERS, rule.id)
        val status = when {
            failure.any { it.containsMatchIn(text) } -> TxnStatus.FAILED
            pending.any { it.containsMatchIn(text) } -> TxnStatus.PENDING
            success.any { it.containsMatchIn(text) } -> TxnStatus.CONFIRMED
            else -> return ScreenResult.Ignored(IgnoreReason.NO_MARKERS, rule.id)
        }
        val direction = if (credit.any { it.containsMatchIn(text) }) Direction.CREDIT else Direction.valueOf(rule.direction)

        val used = ArrayList<String>()
        val amountRaw = first(rule.fields.amount, snap) { v -> (Money.parsePaise(v) ?: Money.findFirst(v))?.let { v to it } }
        val amount = amountRaw?.second
        amountRaw?.first?.let(used::add)
        val markerTexts = success + failure + pending
        var vpa = first(rule.fields.vpa, snap) { Patterns.vpa(it) }
        val payee = first(rule.fields.payee, snap) { v ->
            if (vpa == null) Patterns.vpa(v)?.takeIf { TextNorm.collapse(v).equals(it, true) }?.let { vpa = it; return@first null }
            TextNorm.cleanCounterparty(v)?.takeIf { p -> markerTexts.none { it.matches(p) || it.containsMatchIn(p) && p.length < 30 } }
        }
        val utr = first(rule.fields.utr, snap) { Patterns.utr(it) }
        val accountRaw = first(rule.fields.account, snap) { it.takeIf { s -> s.isNotBlank() } }
        val account = AccountHint.normalise(accountRaw, null, rule.accountDefault)
        val time = first(rule.fields.time, snap) { IstTime.find(it, seenAt) }
        listOfNotNull(payee, vpa, utr, accountRaw).forEach(used::add)

        val missing = buildList {
            if (amount == null) add("amount")
            if (status != TxnStatus.FAILED) {
                val have = mapOf("payee" to payee, "utr" to utr, "vpa" to vpa)
                if (rule.identityFields.isNotEmpty() && rule.identityFields.none { have[it] != null }) add(rule.identityFields.joinToString("|"))
            }
        }
        if (missing.isNotEmpty() || amount == null) return ScreenResult.ExtractionFailed(rule.id, status, missing)

        val occurredAt = time ?: seenAt
        val who = utr ?: TextNorm.key(payee ?: vpa)
        val dedupeKey = Fingerprint.of("a11y", pkg, amount.toString(), who, status.name, direction.name)
        val sourceRef = if (utr != null) dedupeKey else Fingerprint.of(dedupeKey, (occurredAt / 60_000L).toString())
        val excerptLines = snap.lines.filter { l ->
            markerTexts.any { it.containsMatchIn(l.text) } || used.any { u -> u.isNotEmpty() && (l.text.contains(u, ignoreCase = true) || u.contains(l.text)) }
        }.take(8).joinToString(" | ") { it.text }
        val evidence = Evidence(
            id = "ev_" + Fingerprint.of(Source.ACCESSIBILITY.name, sourceRef),
            source = Source.ACCESSIBILITY,
            sourceRef = sourceRef,
            direction = direction,
            amountPaise = amount,
            accountHint = account,
            counterpartyRaw = payee,
            vpa = vpa,
            utr = utr,
            occurredAt = occurredAt,
            seenAt = seenAt,
            status = status,
            app = if ("*" in rule.packages) pkg else rule.app,
            rawExcerpt = Redactor.excerpt(excerptLines),
            parserVersion = ParserVersion.screen(rule.id, rule.version),
        )
        return ScreenResult.Matched(ParsedEvidence(evidence, rule.confidence, rule.id), rule.id, null, dedupeKey)
    }

    private inline fun <T : Any> first(extractors: List<Extractor>, snap: ScreenSnapshot, accept: (String) -> T?): T? {
        for (ex in extractors) for (c in candidates(ex, snap)) accept(c)?.let { return it }
        return null
    }

    private fun candidates(ex: Extractor, snap: ScreenSnapshot): List<String> {
        val base: List<String> = when {
            ex.viewId != null -> snap.byViewIdSuffix(ex.viewId).map { it.text }
            ex.afterLabel != null -> {
                val label = labelRegex.getOrPut(ex.afterLabel) { Regex(ex.afterLabel, OPTS) }
                snap.lines.flatMap { l ->
                    val m = label.find(l.text) ?: return@flatMap emptyList()
                    val rest = l.text.substring(m.range.last + 1).trim().trimStart(':', '-', '#', '.', ' ').trim()
                    val next = snap.lines.getOrNull(l.index + ex.offset)?.text
                    listOfNotNull(rest.takeIf { it.isNotEmpty() }, next)
                }
            }
            else -> listOf(snap.text)
        }
        val r = ex.regex ?: return base
        val regex = extractorRegex.getOrPut(r) { Regex(r, OPTS) }
        return base.flatMap { s -> regex.findAll(s).map { m -> m.groupValues.getOrNull(1)?.takeIf { it.isNotEmpty() } ?: m.value }.toList() }
    }
}
