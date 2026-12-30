package app.ledgerline.ui.components

import kotlin.test.Test
import kotlin.test.assertEquals

class TapeLabelTest {
    @Test fun everyFigureFitsWhenTheyAreFarApart() = assertEquals(1, tapeLabelEvery(spacing = 200f, need = 120f))
    @Test fun figuresThatWouldTouchAreThinnedOut() {
        assertEquals(2, tapeLabelEvery(spacing = 108f, need = 140f))
        assertEquals(4, tapeLabelEvery(spacing = 40f, need = 140f))
    }
    @Test fun noRoomIsNotACrash() = assertEquals(1, tapeLabelEvery(spacing = 0f, need = 140f))
}
