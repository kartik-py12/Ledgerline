package app.ledgerline.wear.platform

import android.view.HapticFeedbackConstants
import android.view.View

/** Haptics per design.md §1.7: tick for bezel steps and chips, confirm on save, reject on errors. */
object Haptics {
    fun tick(view: View, enabled: Boolean = true) { if (enabled) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
    fun confirm(view: View, enabled: Boolean = true) { if (enabled) view.performHapticFeedback(HapticFeedbackConstants.CONFIRM) }
    fun reject(view: View, enabled: Boolean = true) { if (enabled) view.performHapticFeedback(HapticFeedbackConstants.REJECT) }
}
