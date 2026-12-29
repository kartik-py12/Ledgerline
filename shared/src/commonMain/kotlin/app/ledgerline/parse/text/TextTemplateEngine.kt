package app.ledgerline.parse.text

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
import kotlinx.serialization.json.Json

/** Why a message that looked money-related was turned away on purpose. */
enum class RejectReason { OTP, PROMO, REQUEST, UPCOMING, TEMPLATE_REJECT }

/** One message ready for parsing. */
data class TextMessage(
    val channel: TextChannel,
    val packageName: String?,
    val sender: String?,
    val subject: String?,
    val body: String,
    /** Stable id of the message (Gmail message id; notification fingerprint). */
    val ref: String,
    /** When the message arrived (notification postTime / Gmail internalDate). */
    val receivedAt: Long,
    /** When the app read it. */
    val seenAt: Long = receivedAt,
)

sealed interface TextResult {
    data class Matched(val items: List<ParsedEvidence>, val templateId: String) : TextResult
    /** Never carries the message text: an OTP must not travel further than this call. */
    data class Rejected(val reason: RejectReason, val templateId: String? = null) : TextResult
    /** A template's sender/subject fit but no pattern did: the bank may have changed its wording. */
    data class Unparsed(val templateId: String) : TextResult
    data object NoTemplate : TextResult
}

/**
 * Shared engine behind [app.ledgerline.parse.notification.NotificationParser] and
 * [app.ledgerline.parse.email.EmailParser]. Global negatives run before any template:
 * an OTP, a collect/money request, a promo, or a future-debit notice never becomes a transaction.
 */
class TextTemplateEngine(templates: List<TextTemplate>, private val smsPackages: Set<String> = SMS_PACKAGES) {
    private val compiled = templates.map { CompiledTemplate(it) }

    val templates: List<TextTemplate> get() = compiled.map { it.t }

    val smsPackagesView: Set<String> get() = smsPackages

    /** Packages a notification listener should hand over (template packages + SMS apps). */
    val notificationPackages: Set<String> =
        compiled.filter { it.channel == TextChannel.NOTIFICATION }
            .flatMap { c -> c.t.packages.flatMap { if (it == "@sms") smsPackages else setOf(it) } }.toSet()

    fun parse(msg: TextMessage): TextResult {
        val body = TextNorm.collapse(msg.body)
        val lines = keepLines(msg.body)
        val all = listOfNotNull(msg.sender, msg.subject, body).joinToString("\n")
        globalReject(all)?.let { return TextResult.Rejected(it) }
        var unparsed: String? = null
        for (c in compiled) {
            if (c.channel != msg.channel || !c.appliesTo(msg)) continue
            if (c.reject.any { it.containsMatchIn(all) }) return TextResult.Rejected(RejectReason.TEMPLATE_REJECT, c.t.id)
            val items = c.extract(msg, if (c.t.multi) lines else body)
            if (items.isNotEmpty()) return TextResult.Matched(items, c.t.id)
            if (unparsed == null && c.hasSpecificScope) unparsed = c.t.id
        }
        return unparsed?.let { TextResult.Unparsed(it) } ?: TextResult.NoTemplate
    }

    fun parseEvidence(msg: TextMessage): List<Evidence> =
        (parse(msg) as? TextResult.Matched)?.items?.map { it.evidence }.orEmpty()

    /** Runs every template's fixtures; an empty list means all pass. */
    fun selfTest(templateId: String? = null): List<String> = compiled.filter { templateId == null || it.t.id == templateId }.flatMap { c ->
        c.t.fixtures.mapNotNull { f ->
            val ch = c.channel
            val msg = TextMessage(ch, f.input.packageName ?: c.t.packages.firstOrNull()?.let { if (it == "@sms") smsPackages.first() else it },
                f.input.sender, f.input.subject, f.input.body, "fixture-" + f.name, FIXTURE_SEEN_AT)
            checkFixture(c.t, f, parse(msg))
        }
    }

    private fun checkFixture(t: TextTemplate, f: TextFixture, res: TextResult): String? {
        val tag = "${t.id}/${f.name}"
        val e = f.expect
        return when (e.outcome) {
            "NO_MATCH" -> when {
                res is TextResult.Matched -> "$tag: expected no match, got ${res.items.first().evidence}"
                e.reason != null && (res !is TextResult.Rejected || res.reason.name != e.reason) -> "$tag: expected rejection ${e.reason}, got $res"
                else -> null
            }
            "MATCH" -> {
                if (res !is TextResult.Matched) return "$tag: expected match, got $res"
                if (f.count != null && res.items.size != f.count) return "$tag: expected ${f.count} items, got ${res.items.size}"
                val ev = res.items.first().evidence
                val errs = buildList {
                    fun chk(name: String, want: Any?, got: Any?) { if (want != null && want != got) add("$name want=$want got=$got") }
                    chk("template", e.ruleId ?: t.id, res.templateId)
                    chk("status", e.status, ev.status.name)
                    chk("direction", e.direction, ev.direction.name)
                    chk("amountPaise", e.amountPaise, ev.amountPaise)
                    chk("payee", e.payee, ev.counterpartyRaw)
                    chk("vpa", e.vpa, ev.vpa)
                    chk("utr", e.utr, ev.utr)
                    chk("account", e.account, ev.accountHint)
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

    private inner class CompiledTemplate(val t: TextTemplate) {
        val channel = TextChannel.valueOf(t.channel)
        private val packages: Set<String> = t.packages.flatMap { if (it == "@sms") smsPackages else setOf(it) }.toSet()
        private val senders = t.senders.map { Regex(it, OPTS) }
        private val subjects = t.subjects.map { Regex(it, OPTS) }
        private val patterns = t.patterns.map { Regex(it, OPTS) }
        private val groupNames: List<Set<String>> = t.patterns.map { p -> GROUP_NAME.findAll(p).map { it.groupValues[1] }.toSet() }
        val reject = t.rejectIf.map { Regex(it, OPTS) }
        private val credit = Regex(t.creditWords, OPTS)
        val hasSpecificScope = senders.isNotEmpty() || subjects.isNotEmpty() || (packages.isNotEmpty() && packages != smsPackages)

        fun appliesTo(m: TextMessage): Boolean {
            if (channel == TextChannel.NOTIFICATION && packages.isNotEmpty() && m.packageName !in packages) return false
            if (senders.isNotEmpty() && senders.none { r -> m.sender?.let(r::containsMatchIn) == true }) return false
            if (subjects.isNotEmpty() && subjects.none { r -> m.subject?.let(r::containsMatchIn) == true }) return false
            return true
        }

        fun extract(m: TextMessage, body: String): List<ParsedEvidence> {
            for ((i, p) in patterns.withIndex()) {
                val matches = if (t.multi) p.findAll(body).toList() else listOfNotNull(p.find(body))
                val out = matches.mapIndexedNotNull { n, match -> build(m, body, match, groupNames[i], if (t.multi) n else -1) }
                if (out.isNotEmpty()) return out
            }
            return emptyList()
        }

        private fun build(m: TextMessage, body: String, match: MatchResult, names: Set<String>, line: Int): ParsedEvidence? {
            fun g(name: String): String? = if (name in names) match.groups[name]?.value?.trim()?.takeIf { it.isNotEmpty() } else null
            val amount = Money.parsePaise(g("amount")) ?: return null
            val dirWord = g("dir")
            val direction = when {
                dirWord != null -> if (credit.containsMatchIn(dirWord)) Direction.CREDIT else Direction.DEBIT
                else -> Direction.valueOf(t.direction)
            }
            var vpa = Patterns.vpa(g("vpa"))
            val desc = g("desc")
            var payeeRaw = g("payee") ?: desc?.let(::payeeFromDescription)
            if (payeeRaw != null) {
                val v = Patterns.vpa(payeeRaw)
                if (v != null && TextNorm.collapse(payeeRaw).equals(v, ignoreCase = true)) { if (vpa == null) vpa = v; payeeRaw = null }
                else if (v != null && vpa == null) vpa = v
            }
            val payee = TextNorm.cleanCounterparty(payeeRaw)
            val utr = Patterns.utr(g("utr")) ?: Patterns.utr(desc)
            if (vpa == null && desc != null) vpa = Patterns.vpa(desc)
            val have = mapOf("payee" to payee, "vpa" to vpa, "utr" to utr)
            if (t.identityFields.isNotEmpty() && t.identityFields.none { have[it] != null }) return null
            val scope = if (t.multi) match.value else body
            val account = AccountHint.normalise(g("account"), listOfNotNull(m.sender, m.subject, scope).joinToString(" "), t.accountDefault)
            val occurredAt = (g("time")?.let { IstTime.find(it, m.receivedAt) } ?: if (t.multi) null else IstTime.find(body, m.receivedAt))
                ?: m.receivedAt
            val status = t.status?.let { TxnStatus.valueOf(it) } ?: if (FAILED_WORDS.containsMatchIn(scope)) TxnStatus.FAILED else TxnStatus.CONFIRMED
            val source = if (channel == TextChannel.EMAIL) Source.GMAIL else Source.NOTIFICATION
            val sourceRef = if (line >= 0) "${m.ref}#$line" else m.ref
            val evidence = Evidence(
                id = "ev_" + Fingerprint.of(source.name, sourceRef),
                source = source,
                sourceRef = sourceRef,
                direction = direction,
                amountPaise = amount,
                accountHint = account,
                counterpartyRaw = payee,
                vpa = vpa,
                utr = utr,
                occurredAt = occurredAt,
                seenAt = m.seenAt,
                status = status,
                app = t.app,
                rawExcerpt = Redactor.excerpt(scope),
                parserVersion = if (channel == TextChannel.EMAIL) ParserVersion.email(t.id, t.version) else ParserVersion.notification(t.id, t.version),
            )
            return ParsedEvidence(evidence, t.confidence, t.id)
        }
    }

    companion object {
        private val LINE_SPACES = Regex("""[ \t\u00A0]+""")

        /** Collapses spaces but keeps one line per row (statements are read line by line). */
        fun keepLines(s: String): String =
            s.lines().map { it.replace(LINE_SPACES, " ").trim() }.filter { it.isNotEmpty() }.joinToString("\n")

        /**
         * Counterparty from a bank statement narration: "UPI/DR/412345678901/CHAI WALA/YESB/x@y"
         * gives "CHAI WALA"; "NEFT-ACME TECH PVT LTD" gives "ACME TECH PVT LTD"; "ATM WDL" stays.
         */
        fun payeeFromDescription(desc: String): String? {
            val parts = desc.split('/').map { it.trim() }.filter { it.isNotEmpty() }
            val utrAt = parts.indexOfFirst { Patterns.UTR12.matches(it) }
            if (utrAt >= 0 && utrAt + 1 < parts.size) return parts[utrAt + 1]
            return desc.replace(Regex("""^(?:NEFT|IMPS|RTGS|UPI|POS|BY\s+TRANSFER|TO\s+TRANSFER)[\s/:-]+""", RegexOption.IGNORE_CASE), "").trim().ifEmpty { null }
        }

        /** Default SMS apps on the owner's Galaxy S23 (Samsung Messages) and Google Messages. */
        val SMS_PACKAGES: Set<String> = linkedSetOf("com.samsung.android.messaging", "com.google.android.apps.messaging")

        /** seenAt/receivedAt used by every fixture: 2026-12-28T10:45 IST. */
        val FIXTURE_SEEN_AT: Long = IstTime.parseIso("2026-12-28T10:45")!!

        private val OPTS = setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE)
        private val GROUP_NAME = Regex("""\(\?<([a-zA-Z][a-zA-Z0-9]*)>""")

        val json = Json { ignoreUnknownKeys = true }

        private val FAILED_WORDS = Regex("""\b(?:failed|declined|unsuccessful|could\s+not\s+be\s+(?:processed|completed))\b""", RegexOption.IGNORE_CASE)

        private val OTP = Regex(
            """\b[0-9]{4,8}\b\s+(?:is\s+)?(?:your\s+|the\s+)?(?:OTP|one[\s-]?time\s+pass(?:word|code)?|verification\s+code|security\s+code|login\s+code)\b""" +
                """|\b(?:OTP|one[\s-]?time\s+pass(?:word|code)?|verification\s+code|security\s+code)\s*(?:is|:|-|=)?\s*[0-9]{4,8}\b""" +
                """|\b(?:OTP|one[\s-]?time\s+pass(?:word|code)?)\s+for\b[^\n]{0,80}?\bis\s+[0-9]{4,8}\b""" +
                """|\bcode\s+(?:is\s+)?[0-9]{4,8}\b""",
            RegexOption.IGNORE_CASE,
        )
        private val REQUEST = Regex(
            """\b(?:has\s+requested|is\s+requesting|requested\s+(?:money|a\s+payment|₹|Rs|INR)|collect\s+request|payment\s+request|money\s+request|sent\s+you\s+a\s+request|request(?:ed)?\s+(?:of|for)\s+(?:₹|Rs\.?|INR))""",
            RegexOption.IGNORE_CASE,
        )
        private val UPCOMING = Regex(
            """\bwill\s+be\s+(?:auto[\s-]?)?(?:debited|deducted|charged|paid)\b|\bis\s+due\b|\bdue\s+(?:on|by|date)\b|\bscheduled\s+(?:for|on)\b|\bpre[\s-]?debit\b|\bupcoming\s+(?:payment|debit)\b|\bpayment\s+reminder\b""",
            RegexOption.IGNORE_CASE,
        )
        private val PROMO = Regex(
            """\b(?:offer|offers|get\s+up\s*to|cashback\s+(?:up\s*to|of\s+up\s*to)|win\b|pre[\s-]?approved|apply\s+now|limited\s+period|click\s+here|eligible\s+for|exclusive|discount|instant\s+loan|loan\s+(?:of|up\s*to)|shop\s+now|pay\s+now|hurry)""",
            RegexOption.IGNORE_CASE,
        )
        private val DONE = Regex(
            """\b(?:debited|credited|spent|paid\s+to|paid\s+you|received\s+from|sent\s+to|withdrawn|UTR|Ref\s*no|UPI\s+Ref|txn\s+id)\b""",
            RegexOption.IGNORE_CASE,
        )

        /**
         * The global negatives, in order: an OTP wins over everything; then a money request; then a
         * future-debit notice (unless money also moved, e.g. "debited ... next debit scheduled on");
         * a promo only when nothing says money moved.
         */
        fun globalReject(text: String): RejectReason? = when {
            OTP.containsMatchIn(text) -> RejectReason.OTP
            REQUEST.containsMatchIn(text) -> RejectReason.REQUEST
            UPCOMING.containsMatchIn(text) && !DONE.containsMatchIn(UPCOMING.replace(text, " ")) -> RejectReason.UPCOMING
            PROMO.containsMatchIn(text) && !DONE.containsMatchIn(text) -> RejectReason.PROMO
            else -> null
        }

        fun fromJson(json: List<String>): TextTemplateEngine =
            TextTemplateEngine(json.map { this.json.decodeFromString(TextTemplate.serializer(), it) })
    }
}
