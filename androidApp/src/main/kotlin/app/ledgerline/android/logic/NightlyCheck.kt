package app.ledgerline.android.logic

import app.ledgerline.core.Account
import app.ledgerline.core.AccountKind
import app.ledgerline.core.store.BalanceCheck
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.time.ZoneId

/**
 * The nightly balance check: a reminder at the owner's time; their tap opens Slice and starts a short
 * window in which the balance pages they open are read by the normal screen reader (UnreadScreens to
 * CaptureReader to ReaderResults). Ledgerline opens nothing by itself, taps nothing and never sees the
 * PIN. Android-free: the alarm, the notification and the stores come in through [Port].
 */
class NightlyCheck(private val scope: CoroutineScope, private val port: Port) {
    /** Why nothing could be read right now. */
    enum class Block { PAUSED, BANK_MODE, READING_OFF, QUIET, NO_MAC, OLD_ANDROID }

    enum class Target { SLICE, ACCOUNTS, CAPTURE }

    data class Facts(val accounts: List<Account>, val checks: Map<String, BalanceCheck>, val gaps: Set<String>)

    /** A notification. [public] is all the lock screen shows. No text here ever holds an amount. */
    data class Note(val title: String, val text: String, val public: String, val ongoing: Boolean = false, /** The check is over: a tap opens Accounts. */ val over: Boolean = false)

    interface Port {
        fun now(): Long
        fun zone(): ZoneId
        val on: Boolean
        val minuteOfDay: Int
        /** When the next reminder is due; kept across restarts so a late alarm or a reboot can't lose it. */
        var dueAt: Long?
        /** When the running window started, or null. */
        var windowFrom: Long?
        /** Null cancels. Inexact is fine. */
        fun alarm(at: Long?)
        /** Null while the ledger can't be opened. */
        suspend fun facts(): Facts?
        fun block(): Block?
        fun sliceInstalled(): Boolean
        /** What the reader on the Mac is waiting for, in one sentence, or null. */
        fun readerNote(): String?
        /** The page in front is one Android gives nothing for, so it can't be read. */
        fun pageHidden(): Boolean = false
        /** Lets the screen reader read more than its daily share until then. */
        fun allowReading(until: Long?)
        /** Null takes the notification away. */
        fun show(note: Note?)
    }

    private val lock = Mutex()
    private var timer: Job? = null
    @Volatile private var reminding = false
    /** Accounts whose balance was seen in this window but not clearly enough to take. */
    private val unclear = LinkedHashSet<String>()

    /**
     * Sets the alarm for the next reminder and gives the one that is due. Call it on every start,
     * alarm, reboot, clock or time zone change; calling it twice does nothing twice.
     */
    suspend fun arm() = lock.withLock {
        val now = port.now()
        val due = port.dueAt
        val next = if (port.on) nextAt(now, port.minuteOfDay, port.zone()) else null
        port.dueAt = next
        port.alarm(next)
        val from = port.windowFrom
        if (from != null) { if (now - from >= WINDOW_MS) finish() else follow(from) }
        else if (port.on && due != null && now - due in 0..LATE_MS) remind()
    }

    /** The owner changed the switch or the time: an earlier due time no longer counts. */
    suspend fun settingsChanged() {
        lock.withLock { port.dueAt = null; if (!port.on && port.windowFrom == null && reminding) { reminding = false; port.show(null) } }
        arm()
    }

    private suspend fun remind() {
        val f = port.facts()
        if (f != null) {
            val all = toRead(f.accounts)
            if (all.isEmpty() || left(all, f.checks, startOfDay(port.now())).isEmpty()) return
        }
        reminding = true
        port.show(reminder(f?.let { left(toRead(it.accounts), it.checks, startOfDay(port.now())) }.orEmpty(), port.block(), port.sliceInstalled()))
    }

    /** The owner tapped the notification: where to go. Starts the window when something can be read. */
    fun tapped(): Target {
        reminding = false
        val now = port.now()
        port.windowFrom?.takeIf { now - it < WINDOW_MS }?.let { return when { port.block() != null -> Target.CAPTURE; port.pageHidden() -> Target.ACCOUNTS; else -> Target.SLICE } }
        if (port.block() != null) return Target.CAPTURE
        if (!port.sliceInstalled()) return Target.ACCOUNTS
        port.windowFrom = now
        port.allowReading(now + WINDOW_MS)
        scope.launch { lock.withLock { follow(now) } }
        return Target.SLICE
    }

    /** What the reader made of a balance page. */
    suspend fun balances(taken: Set<String>, unclear: Set<String>) {
        lock.withLock { if (port.windowFrom != null) { this.unclear += unclear; this.unclear -= taken } }
        changed()
    }

    /** A balance arrived, capture was paused or resumed, or the reader stopped or went on. */
    suspend fun changed() = lock.withLock {
        val from = port.windowFrom
        when {
            from != null -> if (port.now() - from >= WINDOW_MS) finish() else follow(from)
            reminding -> port.facts()?.let { f ->
                // They were read without the tap: nothing left to remind of.
                if (left(toRead(f.accounts), f.checks, startOfDay(port.now())).isEmpty()) { reminding = false; port.show(null) }
            }
        }
        Unit
    }

    /** Shows how far the window is and ends it once everything is read. Call with [lock] held. */
    private suspend fun follow(from: Long) {
        val f = port.facts()
        val all = f?.let { toRead(it.accounts) }.orEmpty()
        val left = f?.let { left(all, it.checks, startOfDay(from), typedSince = from) } ?: all
        if (f != null && all.isNotEmpty() && left.isEmpty()) return finish()
        port.show(progress(all - left.toSet(), left, left.filter { it.id in unclear }, port.block(), if (port.pageHidden()) HIDDEN else port.readerNote()))
        timer?.cancel()
        timer = scope.launch { delay((from + WINDOW_MS - port.now()).coerceAtLeast(0) + 500); changed() }
    }

    private suspend fun finish() {
        val from = port.windowFrom ?: return
        timer?.cancel()
        port.windowFrom = null
        port.allowReading(null)
        val f = port.facts()
        val all = f?.let { toRead(it.accounts) }.orEmpty()
        port.show(ended(all, f?.let { left(all, it.checks, startOfDay(from), typedSince = from) } ?: all, all.filter { it.id in f?.gaps.orEmpty() }, all.filter { it.id in unclear }, port.block(), port.readerNote()))
        unclear.clear()
    }

    private fun startOfDay(at: Long): Long = port.zone().let { z -> Instant.ofEpochMilli(at).atZone(z).toLocalDate().atStartOfDay(z).toInstant().toEpochMilli() }

    companion object {
        const val WINDOW_MS = 10 * 60_000L
        /** A reminder this late still makes sense (the phone was off, or Android held the alarm back). */
        const val LATE_MS = 2 * 3_600_000L
        const val DEFAULT_MINUTE = 23 * 60
        private const val HIDDEN = "I can't read this Slice page. Tap to type the balance in yourself."
        private const val PUBLIC = "Nightly balance check"

        /** The next [minuteOfDay] after [now] on the clock of [zone]. A time a clock change skips moves on by the change. */
        fun nextAt(now: Long, minuteOfDay: Int, zone: ZoneId): Long {
            val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
            return (0L..2L).asSequence()
                .map { today.plusDays(it).atTime(minuteOfDay / 60, minuteOfDay % 60).atZone(zone).toInstant().toEpochMilli() }
                .first { it > now }
        }

        /** What Slice can show: bank accounts and money set aside. Not cards, cash or other wallets. */
        fun toRead(accounts: List<Account>): List<Account> =
            accounts.filter { !it.archived && it.kind != AccountKind.CARD && it.kind != AccountKind.CASH && (it.kind == AccountKind.BANK || !it.spendable) }

        /**
         * Not read since [since]. A balance the owner typed in counts from [typedSince], the start of the check:
         * [Account.openingAt] is also the day an account was added, which says nothing about tonight.
         */
        fun left(accounts: List<Account>, checks: Map<String, BalanceCheck>, since: Long, typedSince: Long = Long.MAX_VALUE): List<Account> =
            accounts.filter { (checks[it.id]?.at ?: Long.MIN_VALUE) < since && it.openingAt < typedSince }

        private fun names(a: List<Account>) = a.joinToString(", ") { it.name }

        /** The figure on the page and the balance here differ, and the picture may be to blame: only the owner can tell. */
        private fun notClear(a: List<Account>): String? = if (a.isEmpty()) null else "I saw a different figure for ${names(a)} but couldn't read it clearly, so check it in Accounts."

        private fun why(b: Block): String = when (b) {
            Block.PAUSED -> "Capture is paused, so I can't read your balances. Tap to resume it first."
            Block.BANK_MODE -> "Bank mode is on, so I can't read your balances. Tap to turn screen reading on first."
            Block.READING_OFF -> "Screen reading is off, so I can't read your balances. Tap to turn it on first."
            Block.QUIET -> "Slice is on your quiet list, so I can't read your balances. Tap to change that."
            Block.NO_MAC -> "Your Mac reads these pages and it isn't connected or Mac AI is off, so I can't read your balances now."
            Block.OLD_ANDROID -> "Reading balances from Slice needs Android 14 or newer."
        }

        fun reminder(left: List<Account>, block: Block?, sliceInstalled: Boolean): Note = Note(
            "Nightly balance check",
            when {
                block != null -> why(block)
                !sliceInstalled -> "Slice isn't on this phone. Tap to check your balances in Ledgerline."
                left.isEmpty() -> "Tap to open Slice and look at your balances. I read each one as it shows."
                else -> "Tap to open Slice and look at ${names(left)}. I read each balance as it shows."
            },
            PUBLIC,
        )

        fun progress(done: List<Account>, left: List<Account>, unclear: List<Account>, block: Block?, readerNote: String?): Note = Note(
            "Checking balances",
            listOfNotNull(
                if (done.isNotEmpty()) "Read: ${names(done)}." else null,
                if (left.isNotEmpty()) "Left: ${names(left)}." else null,
                notClear(unclear),
                block?.let(::why) ?: readerNote,
            ).joinToString(" "),
            PUBLIC, ongoing = true,
        )

        fun ended(all: List<Account>, left: List<Account>, gaps: List<Account>, unclear: List<Account>, block: Block?, readerNote: String?): Note {
            val gap = if (gaps.isEmpty()) null else "Something may be missing in ${names(gaps)}. Tap to look."
            return if (left.isEmpty()) Note("All balances read", gap ?: "They match the payments I saw.", PUBLIC, over = true)
            else Note("Balance check ended", listOfNotNull("Not read: ${names(left)}.", notClear(unclear.filter { it in left }), block?.let(::why) ?: readerNote, gap).joinToString(" "), PUBLIC, over = true)
        }
    }
}
