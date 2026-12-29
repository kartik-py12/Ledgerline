package app.ledgerline.android.logic

import app.ledgerline.android.system.DataLockText
import app.ledgerline.core.Direction
import app.ledgerline.core.Evidence
import app.ledgerline.core.Source
import app.ledgerline.core.store.InMemoryLedgerStore
import app.ledgerline.core.store.LedgerBook
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.Executors

/**
 * Review finding 4, writer side: a ledger that won't open used to rethrow inside a SupervisorJob
 * with no handler (the process died, and every start crash-looped), and before that every read and
 * write waited forever. Now the failure is a state, reads and writes fail at once, captured evidence
 * waits, and a retry opens the book and ingests it.
 */
class LedgerWriterRecoveryTest {
    private val now = 1_798_436_700_000L
    private fun ev(id: String) = Evidence(id, Source.NOTIFICATION, "n:$id", Direction.DEBIT, 120_00, "INR", null, "Chai Wala", null, null, now, now, parserVersion = "t1")

    @Test fun anUnopenableLedgerIsAStateNotACrash() = runBlocking {
        val exec = Executors.newSingleThreadExecutor()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        var attempts = 0
        val store = InMemoryLedgerStore()
        val writer = LedgerWriter({
            attempts++
            if (attempts == 1) throw IllegalStateException("db locked", SecretUnreadableException("db.passphrase.v1", RuntimeException("keystore")))
            LedgerBook(store)
        }, scope, exec.asCoroutineDispatcher())
        try {
            val failed = withTimeout(3_000) { writer.state.first { it is LedgerWriter.State.Failed } } as LedgerWriter.State.Failed
            assertTrue(failed.keyUnreadable)
            assertNotNull("the owner is told", DataLockText.of(failed))
            assertTrue("the writer's scope is still alive", scope.coroutineContext[kotlinx.coroutines.Job]!!.isActive)

            // Reads fail fast instead of hanging forever.
            try {
                withTimeout(2_000) { writer.read { it.ledger.transactions().size } }
                fail("expected LedgerUnavailableException")
            } catch (e: LedgerWriter.LedgerUnavailableException) { /* expected */ }

            // Captured evidence is kept, not dropped.
            assertTrue(writer.submit(ev("e1")))

            writer.retryOpen()
            withTimeout(3_000) { writer.state.first { it == LedgerWriter.State.Ready } }
            assertNull(DataLockText.of(writer.state.value))
            withTimeout(3_000) { while (writer.read { it.ledger.transactions().size } < 1) delay(10) }
            assertEquals(1, store.evidence().size)
            assertEquals(2, attempts)
            assertTrue(writer.version.value >= 1)
        } finally {
            scope.cancel(); exec.shutdownNow()
        }
    }
}

/** Repository writes apply in the order they were made, even when many are made at once. */
class LedgerWriterOrderTest {
    @Test fun queuedWritesKeepTheCallersOrder() = runBlocking {
        val exec = Executors.newSingleThreadExecutor()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val store = InMemoryLedgerStore()
        val writer = LedgerWriter({ LedgerBook(store) }, scope, exec.asCoroutineDispatcher())
        try {
            val seen = java.util.Collections.synchronizedList(ArrayList<Int>())
            val all = (1..200).map { i -> writer.enqueueWrite { seen += i } }
            all.forEach { it.await() }
            assertEquals((1..200).toList(), seen.toList())
        } finally {
            scope.cancel(); exec.shutdownNow()
        }
    }
}
