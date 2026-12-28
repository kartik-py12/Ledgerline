package app.ledgerline.ui

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.runComposeUiTest
import app.ledgerline.ui.preview.PreviewCatalog
import kotlin.test.Test
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class PreviewCatalogTest {
    @Test
    fun catalogHasUniqueIds() {
        val ids = PreviewCatalog.screens.map { it.id }
        assertTrue(ids.isNotEmpty())
        assertTrue(ids.size == ids.toSet().size, "duplicate preview ids: $ids")
    }

    @Test
    fun everyCatalogScreenComposesHeadless() {
        PreviewCatalog.screens.forEach { screen ->
            runComposeUiTest {
                setContent { screen.content() }
                onRoot().assertExists()
            }
        }
    }
}
