package app.ledgerline.ui

import app.ledgerline.core.Direction
import app.ledgerline.ui.components.Tab
import app.ledgerline.ui.data.FakeRepository
import app.ledgerline.ui.nav.Navigator
import app.ledgerline.ui.nav.Route
import app.ledgerline.ui.screens.detail.DetailSheet
import app.ledgerline.ui.screens.detail.TxnDetailPresenter
import app.ledgerline.ui.screens.detail.TxnDetailUiState
import kotlinx.coroutines.test.TestScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NavigatorAndSplitTest {
    @Test fun systemBackClosesTheAskSheetThenPopsThenLetsTheActivityFinish() {
        val n = Navigator()
        assertFalse(n.canGoBack)
        n.push(Route.Txn("t1"))
        n.openOverlay()
        assertTrue(n.canGoBack)
        assertTrue(n.back())
        assertFalse(n.overlay.value)
        assertEquals(Route.Txn("t1"), n.current) // the sheet closed, the screen stayed
        assertTrue(n.back())
        assertEquals(Route.Root(Tab.Today), n.current)
        assertFalse(n.canGoBack)
        assertFalse(n.back())
    }

    @Test fun saveSplitGoesThroughTheRepositoryWithTheRealGroupId() {
        var shared: Pair<String, String>? = null
        val repo = object : app.ledgerline.ui.data.LedgerRepository by FakeRepository() {
            override fun shareToGroup(txnId: String, groupId: String) { shared = txnId to groupId }
        }
        val t = repo.transactions().first { it.direction == Direction.DEBIT }
        val p = TxnDetailPresenter(repo, TestScope(), t.id)
        p.refresh()
        val groupId = (p.state.value as TxnDetailUiState.Content).groupId
        assertEquals(repo.groups().first().group.id, groupId)
        p.openSheet(DetailSheet.Split)
        p.saveSplit(groupId!!)
        assertEquals(t.id to groupId, shared)
    }

    @Test fun previewsStillNoteTheSplitOnThePayment() {
        val repo = FakeRepository()
        val t = repo.transactions().first { it.direction == Direction.DEBIT }
        repo.shareToGroup(t.id, repo.groups().first().group.id)
        assertTrue(repo.transaction(t.id)!!.note!!.startsWith("Split with"))
    }
}
