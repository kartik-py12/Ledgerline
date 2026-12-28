package app.ledgerline.wear.complication

import android.app.PendingIntent
import android.content.Intent
import androidx.wear.watchface.complications.data.ComplicationData
import androidx.wear.watchface.complications.data.ComplicationText
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.data.PlainComplicationText
import androidx.wear.watchface.complications.data.RangedValueComplicationData
import androidx.wear.watchface.complications.data.ShortTextComplicationData
import androidx.wear.watchface.complications.datasource.ComplicationRequest
import androidx.wear.watchface.complications.datasource.SuspendingComplicationDataSourceService
import app.ledgerline.wear.data.WatchGraph
import app.ledgerline.wear.logic.ComplicationModel
import app.ledgerline.wear.logic.ComplicationUi
import app.ledgerline.wear.ui.MainActivity

/**
 * "Safe to spend left today" complication (design.md §4.8): SHORT_TEXT "₹290" / "left" and
 * RANGED_VALUE 0..safe. Pushed by WatchGraph.refreshGlances() whenever /ledgerline/today changes;
 * the manifest also asks for a 30-minute refresh so the day rollover shows without new data.
 */
class LeftTodayComplicationService : SuspendingComplicationDataSourceService() {

    override fun getPreviewData(type: ComplicationType): ComplicationData? = build(type, ComplicationModel.PREVIEW, null)

    override suspend fun onComplicationRequest(request: ComplicationRequest): ComplicationData? {
        val store = WatchGraph.store(this)
        val ui = ComplicationModel.of(store.today.value, System.currentTimeMillis(), store.queue.value.pendingSpentPaise)
        return build(request.complicationType, ui, tapIntent())
    }

    private fun tapIntent(): PendingIntent = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun plain(s: String): ComplicationText = PlainComplicationText.Builder(s).build()

    private fun build(type: ComplicationType, ui: ComplicationUi, tap: PendingIntent?): ComplicationData? = when (type) {
        ComplicationType.SHORT_TEXT -> ShortTextComplicationData.Builder(plain(ui.text), plain(ui.contentDescription))
            .setTitle(plain(ui.title))
            .apply { if (tap != null) setTapAction(tap) }
            .build()
        ComplicationType.RANGED_VALUE -> RangedValueComplicationData.Builder(ui.value, ui.min, ui.max, plain(ui.contentDescription))
            .setText(plain(ui.text))
            .setTitle(plain(ui.title))
            .apply { if (tap != null) setTapAction(tap) }
            .build()
        else -> null
    }
}
