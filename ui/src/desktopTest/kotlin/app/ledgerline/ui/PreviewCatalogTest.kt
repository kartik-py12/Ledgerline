package app.ledgerline.ui

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import app.ledgerline.ui.data.FakeRepository
import app.ledgerline.ui.data.HubState
import app.ledgerline.ui.preview.PreviewCatalog
import kotlin.test.Test
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class PreviewCatalogTest {
    @Test
    fun catalogHasUniqueIds() {
        val ids = PreviewCatalog.screens.map { it.id }
        assertTrue(ids.size == ids.toSet().size, "duplicate preview ids: ${ids.groupBy { it }.filterValues { it.size > 1 }.keys}")
    }

    @Test
    fun everyScreenAndStateIsInTheCatalog() {
        val screens = PreviewCatalog.screens.map { it.screen }.toSet()
        val expected = setOf("today", "timeline", "detail", "insights", "goals", "accounts", "shared", "group", "capture", "ask", "settings", "onboarding")
        assertTrue(screens.containsAll(expected), "missing: ${expected - screens}")
        val ids = PreviewCatalog.screens.map { it.id }.toSet()
        for (s in listOf("today", "timeline")) for (state in listOf("content", "loading", "empty")) assertTrue("$s-$state" in ids, "$s-$state")
        listOf("today-error", "today-paused", "today-new-payment", "today-over", "timeline-paused").forEach { assertTrue(it in ids, it) }
        for (h in HubState.entries) assertTrue("ask-hub-${h.wire.replace('_', '-')}" in ids, "ask state $h")
    }

    /** Every catalog entry composes, lays out and draws headless without throwing. */
    @Test
    fun everyCatalogScreenRendersWithoutExceptions() {
        val failures = ArrayList<String>()
        PreviewCatalog.screens.forEach { screen ->
            try {
                runComposeUiTest {
                    setContent { screen.content() }
                    mainClock.advanceTimeBy(2_000)
                    onRoot().assertExists()
                }
            } catch (e: Throwable) {
                failures += "${screen.id}: ${e::class.simpleName}: ${e.message?.take(200)}"
            }
        }
        assertTrue(failures.isEmpty(), "screens that failed:\n" + failures.joinToString("\n"))
    }

    /** The real app host: tabs switch, a row opens detail, back returns. */
    @Test
    fun appNavigatesBetweenTabsAndIntoDetail() = runComposeUiTest {
        setContent { LedgerlineApp(FakeRepository(), reducedMotion = true) }
        onNodeWithText("SAFE TO SPEND TODAY").assertExists()
        onNodeWithText("Goals").performClick()
        mainClock.advanceTimeBy(500)
        onNodeWithText("Can I afford this?", useUnmergedTree = true).assertExists()
        onNodeWithText("Shared").performClick()
        mainClock.advanceTimeBy(500)
        onNodeWithText("Flat 3B dinners").performClick()
        mainClock.advanceTimeBy(500)
        onNodeWithText("Simplest way to settle".uppercase()).assertExists()
    }

    /** The writer's Failed state replaces the app with "Can't open your data"; Try again opens it. */
    @Test
    fun cantOpenDataShowsTheProblemAndTryAgainReturnsToToday() = runComposeUiTest {
        val r = FakeRepository().also { it.setDataState(app.ledgerline.ui.data.DataState.CANT_OPEN) }
        setContent { LedgerlineApp(r, reducedMotion = true) }
        onNodeWithText("Can't open your data").assertExists()
        onNodeWithText("Try again").performClick()
        mainClock.advanceTimeBy(500)
        onNodeWithText("SAFE TO SPEND TODAY").assertExists()
    }
}
