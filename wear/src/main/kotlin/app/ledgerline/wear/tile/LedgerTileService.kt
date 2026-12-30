package app.ledgerline.wear.tile

import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ColorBuilders.argb
import androidx.wear.protolayout.DimensionBuilders.degrees
import androidx.wear.protolayout.DimensionBuilders.dp
import androidx.wear.protolayout.DimensionBuilders.expand
import androidx.wear.protolayout.DimensionBuilders.sp
import androidx.wear.protolayout.DimensionBuilders.wrap
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.TimelineBuilders
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import androidx.wear.tiles.TileService
import app.ledgerline.wear.data.WatchGraph
import app.ledgerline.wear.logic.RingArc
import app.ledgerline.wear.logic.RingModel
import app.ledgerline.wear.logic.TileModel
import app.ledgerline.wear.logic.TileUi
import app.ledgerline.wear.logic.WatchTokens
import app.ledgerline.wear.ui.MainActivity
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.launch

/**
 * "Ledgerline today" tile (design.md §4.7): safe-to-spend ring, what's left, + Add and Ask chips, and
 * the capture line (paused: tap to resume; capturing: tap opens the Capture screen to pause).
 * Data comes from the cached /ledgerline/today; WatchGraph.refreshGlances() asks for a redraw on change.
 */
class LedgerTileService : TileService() {

    override fun onTileRequest(requestParams: RequestBuilders.TileRequest): ListenableFuture<TileBuilders.Tile> {
        val store = WatchGraph.store(this)
        val now = System.currentTimeMillis()
        val clicked = requestParams.currentState.lastClickableId
        var resuming = false
        if (clicked == TileModel.CLICK_RESUME) {
            resuming = true
            WatchGraph.scope.launch { store.resumeCapture() }
        }
        val q = store.queue.value
        val ui = TileModel.of(store.today.value, now, store.phoneReachable.value, q.pendingSpentPaise, q.waiting.size)
        val root = layout(ui, resuming)
        val tile = TileBuilders.Tile.Builder()
            .setResourcesVersion(RESOURCES_VERSION)
            .setFreshnessIntervalMillis(15 * 60 * 1000L) // day rollover and staleness even without new data
            .setTileTimeline(TimelineBuilders.Timeline.fromLayoutElement(root))
            .build()
        return ImmediateFuture(tile)
    }

    override fun onTileResourcesRequest(requestParams: RequestBuilders.ResourcesRequest): ListenableFuture<ResourceBuilders.Resources> =
        ImmediateFuture(ResourceBuilders.Resources.Builder().setVersion(RESOURCES_VERSION).build())

    private fun color(c: Long) = argb(WatchTokens.argbInt(c))

    private fun text(s: String, size: Float, c: Long, bold: Boolean = false): LayoutElementBuilders.Text =
        LayoutElementBuilders.Text.Builder()
            .setText(s)
            .setMaxLines(1)
            .setFontStyle(
                LayoutElementBuilders.FontStyle.Builder()
                    .setSize(sp(size))
                    .setColor(color(c))
                    .setWeight(if (bold) LayoutElementBuilders.FONT_WEIGHT_BOLD else LayoutElementBuilders.FONT_WEIGHT_NORMAL)
                    .build(),
            )
            .build()

    private fun launchAction(screen: String): ActionBuilders.LaunchAction =
        ActionBuilders.LaunchAction.Builder()
            .setAndroidActivity(
                ActionBuilders.AndroidActivity.Builder()
                    .setPackageName(packageName)
                    .setClassName(MainActivity::class.java.name)
                    .addKeyToExtraMapping(MainActivity.EXTRA_SCREEN, ActionBuilders.AndroidStringExtra.Builder().setValue(screen).build())
                    .build(),
            )
            .build()

    private fun clickable(id: String, action: ActionBuilders.Action, description: String) =
        ModifiersBuilders.Modifiers.Builder()
            .setClickable(ModifiersBuilders.Clickable.Builder().setId(id).setOnClick(action).build())
            .setSemantics(ModifiersBuilders.Semantics.Builder().setContentDescription(description).build())

    private fun chip(label: String, id: String, screen: String, primary: Boolean): LayoutElementBuilders.LayoutElement =
        LayoutElementBuilders.Box.Builder()
            .setWidth(wrap()).setHeight(dp(36f))
            .setModifiers(
                clickable(id, launchAction(screen), label)
                    .setBackground(
                        ModifiersBuilders.Background.Builder()
                            .setColor(color(if (primary) WatchTokens.LIME else WatchTokens.NIGHT2))
                            .setCorner(ModifiersBuilders.Corner.Builder().setRadius(dp(18f)).build())
                            .build(),
                    )
                    .setPadding(ModifiersBuilders.Padding.Builder().setStart(dp(14f)).setEnd(dp(14f)).build())
                    .build(),
            )
            .addContent(text(label, 13f, if (primary) WatchTokens.INK else WatchTokens.PAPER_TEXT, bold = true))
            .build()

    private fun arc(lengthDeg: Float, c: Long): LayoutElementBuilders.LayoutElement =
        LayoutElementBuilders.Arc.Builder()
            .setAnchorAngle(degrees(0f))
            .setAnchorType(LayoutElementBuilders.ARC_ANCHOR_START)
            .addContent(LayoutElementBuilders.ArcLine.Builder().setLength(degrees(lengthDeg)).setThickness(dp(8f)).setColor(color(c)).build())
            .build()

    private fun layout(ui: TileUi, resuming: Boolean): LayoutElementBuilders.LayoutElement {
        val centre = LayoutElementBuilders.Column.Builder()
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .setModifiers(clickable(TileModel.CLICK_OPEN, launchAction("today"), ui.contentDescription).build())
            .addContent(text(ui.centre, 34f, if (ui.over) WatchTokens.TANGERINE_N else WatchTokens.PAPER_TEXT, bold = true))
            .addContent(text(ui.stale ?: ui.caption, 13f, if (ui.stale != null) WatchTokens.TANGERINE_N else WatchTokens.PAPER_TEXT2))
            .build()

        val chips = LayoutElementBuilders.Row.Builder()
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .addContent(chip("+ Add", TileModel.CLICK_ADD, "quickadd", primary = true))
            .apply {
                if (ui.askVisible) {
                    addContent(LayoutElementBuilders.Spacer.Builder().setWidth(dp(8f)).build())
                    addContent(chip("Ask", TileModel.CLICK_ASK, "ask", primary = false))
                }
            }
            .build()

        val captureLine = if (resuming) "Resuming…" else ui.captureLine
        val capture = LayoutElementBuilders.Box.Builder()
            .setWidth(wrap()).setHeight(dp(32f))
            .setModifiers(
                (if (ui.paused && !resuming) clickable(TileModel.CLICK_RESUME, ActionBuilders.LoadAction.Builder().build(), "Resume capture")
                else clickable(TileModel.CLICK_OPEN_CAPTURE, launchAction("capture"), "Capture: ${ui.captureLine}"))
                    .setPadding(ModifiersBuilders.Padding.Builder().setStart(dp(10f)).setEnd(dp(10f)).build())
                    .build(),
            )
            .addContent(text(captureLine, 12f, if (ui.paused) WatchTokens.TANGERINE_N else WatchTokens.PAPER_TEXT2))
            .build()

        val column = LayoutElementBuilders.Column.Builder()
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .addContent(text("LEDGERLINE", 11f, WatchTokens.PAPER_TEXT2))
            .addContent(LayoutElementBuilders.Spacer.Builder().setHeight(dp(6f)).build())
            .addContent(centre)
            .addContent(LayoutElementBuilders.Spacer.Builder().setHeight(dp(10f)).build())
            .addContent(chips)
            .addContent(LayoutElementBuilders.Spacer.Builder().setHeight(dp(4f)).build())
            .addContent(capture)
            .build()

        val box = LayoutElementBuilders.Box.Builder().setWidth(expand()).setHeight(expand())
        // The same arcs as the app's ring (RingModel): over = empty track plus a tangerine arc, no lime.
        val arcs = if (ui.loading) RingModel.arcs(0f, 0f) else RingModel.arcs(ui.leftFraction, ui.overFraction)
        for (a in arcs) {
            box.addContent(arc(a.sweepDeg, when (a.role) {
                RingArc.Role.TRACK -> WatchTokens.NIGHT2
                RingArc.Role.LEFT -> WatchTokens.LIME
                RingArc.Role.OVER -> WatchTokens.TANGERINE_N
            }))
        }
        return box.addContent(column).build()
    }

    companion object {
        const val RESOURCES_VERSION = "1"
    }
}
