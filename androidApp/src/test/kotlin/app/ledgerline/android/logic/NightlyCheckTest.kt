package app.ledgerline.android.logic

import app.ledgerline.android.logic.NightlyCheck.Block
import app.ledgerline.android.logic.NightlyCheck.Target
import app.ledgerline.core.Account
import app.ledgerline.core.AccountKind
import app.ledgerline.core.store.BalanceCheck
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/** Made-up accounts and amounts. */
class NightlyCheckTest {
    private val ist = ZoneId.of("Asia/Kolkata")
    private fun at(s: String, z: ZoneId = ist) = LocalDateTime.parse(s).atZone(z).toInstant().toEpochMilli()

    private class FakePort(var clock: Long, var tz: ZoneId) : NightlyCheck.Port {
        override var on = true
        override var minuteOfDay = 23 * 60
        override var dueAt: Long? = null
        override var windowFrom: Long? = null
        var alarmAt: Long? = null
        var facts: NightlyCheck.Facts? = null
        var blocked: Block? = null
        var slice = true
        var reader: String? = null
        var allowed: Long? = null
        var note: NightlyCheck.Note? = null
        var shown = 0
        override fun now() = clock
        override fun zone() = tz
        override fun alarm(at: Long?) { alarmAt = at }
        override suspend fun facts() = facts
        override fun block() = blocked
        override fun sliceInstalled() = slice
        override fun readerNote() = reader
        var hidden = false
        override fun pageHidden() = hidden
        override fun allowReading(until: Long?) { allowed = until }
        override fun show(note: NightlyCheck.Note?) { this.note = note; shown++ }
    }

    private val accounts = listOf(
        Account("a", "Slice"), Account("b", "Test Bank", last4 = "1234"), Account("j", "Jar", spendable = false),
        Account("c", "Card", AccountKind.CARD, spendable = false), Account("w", "Cash", AccountKind.CASH), Account("old", "Old", archived = true),
    )
    private fun facts(vararg read: Pair<String, Long>, gaps: Set<String> = emptySet()) =
        NightlyCheck.Facts(accounts, read.associate { (id, t) -> id to BalanceCheck(id, 123_45, 0, 123_45, t, true) }, gaps)

    private val port = FakePort(at("2026-12-30T12:00"), ist).also { it.facts = facts() }
    // Window timers must not run by themselves here: a finished scope drops them.
    private fun check() = NightlyCheck(CoroutineScope(Job().apply { cancel() }), port)

    @Test fun theNextTimeIsOnThePhonesClock() {
        val eleven = 23 * 60
        assertEquals(at("2026-12-30T23:00"), NightlyCheck.nextAt(at("2026-12-30T12:00"), eleven, ist))
        assertEquals("exactly now is done, not next", at("2026-12-31T23:00"), NightlyCheck.nextAt(at("2026-12-30T23:00"), eleven, ist))
        assertEquals(at("2026-12-31T00:15"), NightlyCheck.nextAt(at("2026-12-30T23:30"), 15, ist))
        val london = ZoneId.of("Europe/London")
        assertEquals(at("2026-12-30T23:00", london), NightlyCheck.nextAt(at("2026-12-30T23:30"), eleven, london))
        // 01:30 doesn't exist on the night London's clocks go forward; 23:00 stays 23:00 across it.
        assertEquals(at("2027-03-28T02:30", london), NightlyCheck.nextAt(at("2027-03-28T00:00", london), 90, london))
        assertEquals(at("2027-03-28T23:00", london), NightlyCheck.nextAt(at("2027-03-27T23:00", london), eleven, london))
    }

    @Test fun remindsOnceAndSetsTomorrow() = runBlocking {
        val c = check()
        c.arm()
        assertEquals(at("2026-12-30T23:00"), port.alarmAt)
        assertNull(port.note)
        port.clock = at("2026-12-30T23:04") // inexact: a few minutes late
        c.arm(); c.arm()
        assertEquals("a restart at the same moment doesn't remind twice", 1, port.shown)
        assertEquals("Tap to open Slice and look at Slice, Test Bank, Jar. I read each balance as it shows.", port.note!!.text)
        assertEquals(at("2026-12-31T23:00"), port.alarmAt)
    }

    @Test fun aRebootKeepsTonightAndALongSleepSkipsIt() = runBlocking {
        check().arm()
        port.alarmAt = null // the reboot cleared it
        check().arm()
        assertEquals(at("2026-12-30T23:00"), port.alarmAt)
        port.clock = at("2026-12-31T00:20") // was off at 23:00
        check().arm()
        assertEquals(1, port.shown)
        port.clock = at("2027-01-01T09:00")
        check().arm()
        assertEquals("ten hours late is no use", 1, port.shown)
    }

    @Test fun aNewTimeZoneMovesTheReminder() = runBlocking {
        val c = check()
        c.arm()
        port.tz = ZoneId.of("Asia/Dubai")
        c.arm()
        assertEquals(at("2026-12-30T23:00", port.tz), port.alarmAt)
    }

    @Test fun offCancelsAndANewTimeCounts() = runBlocking {
        val c = check()
        c.arm()
        port.on = false; c.settingsChanged()
        assertNull(port.alarmAt)
        port.clock = at("2026-12-30T23:01"); c.arm()
        assertNull(port.note)
        port.on = true; port.minuteOfDay = 22 * 60; c.settingsChanged()
        assertNull("turning it on after the time doesn't remind at once", port.note)
        assertEquals(at("2026-12-31T22:00"), port.alarmAt)
    }

    @Test fun skipsWhenEverythingWasReadToday() = runBlocking {
        val c = check()
        c.arm()
        port.clock = at("2026-12-30T23:00")
        val today = at("2026-12-30T09:00")
        port.facts = facts("a" to today, "b" to today, "j" to today)
        c.arm()
        assertNull(port.note)
        port.clock = at("2026-12-31T23:00")
        port.facts = facts("a" to at("2026-12-31T10:00"), "b" to today, "j" to today) // yesterday's don't count
        c.arm()
        assertEquals("Tap to open Slice and look at Test Bank, Jar. I read each balance as it shows.", port.note!!.text)
        port.facts = NightlyCheck.Facts(emptyList(), emptyMap(), emptySet())
        port.shown = 0; port.clock = at("2027-01-01T23:00"); c.arm()
        assertEquals("nothing to read without accounts", 0, port.shown)
    }

    @Test fun theTapOpensTheWindowAndReadingsFillIt() = runBlocking {
        val c = check()
        assertNull(port.allowed)
        assertEquals(Target.SLICE, c.tapped())
        val from = port.clock
        assertEquals(from + NightlyCheck.WINDOW_MS, port.allowed)
        port.clock += 60_000
        port.facts = facts("a" to port.clock); c.changed()
        assertEquals("Read: Slice. Left: Test Bank, Jar.", port.note!!.text)
        assertTrue(port.note!!.ongoing)
        assertEquals("a second tap keeps the same window", Target.SLICE, c.tapped())
        assertEquals(from, port.windowFrom)
        port.facts = facts("a" to port.clock, "b" to port.clock, "j" to port.clock, gaps = setOf("b")); c.changed()
        assertEquals("All balances read", port.note!!.title)
        assertEquals("Something may be missing in Test Bank. Tap to look.", port.note!!.text)
        assertFalse(port.note!!.ongoing)
        assertNull(port.windowFrom); assertNull(port.allowed)
    }

    @Test fun anUnclearFigureIsHandedToTheOwner() = runBlocking {
        val c = check()
        c.tapped()
        port.facts = facts("a" to port.clock)
        c.balances(setOf("a"), setOf("b"))
        assertEquals("Read: Slice. Left: Test Bank, Jar. I saw a different figure for Test Bank but couldn't read it clearly, so check it in Accounts.", port.note!!.text)
        port.facts = facts("a" to port.clock, "b" to port.clock)
        c.balances(setOf("b"), emptySet())
        assertEquals("a clearer look settles it", "Read: Slice, Test Bank. Left: Jar.", port.note!!.text)
    }

    @Test fun aHiddenPageIsSaidAndATypedBalanceCounts() = runBlocking {
        val c = check()
        c.tapped()
        port.facts = NightlyCheck.Facts(accounts.map { it.copy(openingAt = port.clock - 3_600_000) }, emptyMap(), emptySet()); c.changed()
        assertEquals("accounts added earlier today aren't read by that", "Left: Slice, Test Bank, Jar.", port.note!!.text)
        port.hidden = true; c.changed()
        assertTrue(port.note!!.text, "I can't read this Slice page" in port.note!!.text)
        assertEquals("the tap goes where the balance can be typed", Target.ACCOUNTS, c.tapped())
        port.facts = NightlyCheck.Facts(accounts.map { if (it.id == "a") it.copy(openingAt = port.clock) else it }, emptyMap(), emptySet()); c.changed()
        assertTrue(port.note!!.text, port.note!!.text.startsWith("Read: Slice. Left: Test Bank, Jar."))
        port.hidden = false; c.changed()
        assertEquals("Read: Slice. Left: Test Bank, Jar.", port.note!!.text)
        assertEquals(Target.SLICE, c.tapped())
    }

    @Test fun theWindowEndsEvenAfterARestart() = runBlocking {
        check().tapped()
        port.facts = facts("a" to port.clock)
        port.reader = "2 messages are waiting for your Mac to read."
        port.clock += NightlyCheck.WINDOW_MS + 1
        check().arm() // a new process: the timer is gone, the start time isn't
        assertEquals("Balance check ended", port.note!!.title)
        assertEquals("Not read: Test Bank, Jar. 2 messages are waiting for your Mac to read.", port.note!!.text)
        assertNull(port.windowFrom); assertNull(port.allowed)
    }

    @Test fun whatStopsReadingIsSaidAndNoWindowOpens() = runBlocking {
        val c = check()
        for (b in Block.entries) {
            port.blocked = b; port.dueAt = port.clock; port.note = null
            c.arm()
            assertTrue("$b: ${port.note?.text}", "read" in port.note!!.text.lowercase() && port.note!!.text != NightlyCheck.reminder(accounts, null, true).text)
            assertEquals(Target.CAPTURE, c.tapped())
            assertNull(port.windowFrom)
        }
        port.blocked = null; c.tapped()
        port.blocked = Block.PAUSED; c.changed()
        assertTrue("paused in the middle", "Capture is paused" in port.note!!.text)
    }

    @Test fun withoutSliceTheTapOpensAccounts() = runBlocking {
        port.slice = false; port.dueAt = port.clock
        val c = check(); c.arm()
        assertTrue("Slice isn't on this phone" in port.note!!.text)
        assertEquals(Target.ACCOUNTS, c.tapped())
        assertNull(port.windowFrom)
    }

    @Test fun theReminderGoesAwayWhenTheBalancesWereReadWithoutIt() = runBlocking {
        port.dueAt = port.clock
        val c = check(); c.arm()
        port.facts = facts("a" to port.clock, "b" to port.clock, "j" to port.clock); c.changed()
        assertNull(port.note)
    }

    @Test fun noNoteHoldsAnAmountAndTheLockScreenNamesNoAccount() {
        val real = NightlyCheck.toRead(accounts)
        val notes = listOf(null, *Block.entries.toTypedArray()).flatMap { b ->
            listOf(NightlyCheck.reminder(real, b, true), NightlyCheck.progress(real.take(1), real.drop(1), real, b, null), NightlyCheck.ended(real, real, real, real, b, null), NightlyCheck.ended(real, emptyList(), real, real, b, null))
        }
        for (n in notes) {
            assertFalse(n.text, "₹" in n.title + n.text + n.public || "123" in n.text)
            assertEquals("Nightly balance check", n.public)
        }
    }
}
