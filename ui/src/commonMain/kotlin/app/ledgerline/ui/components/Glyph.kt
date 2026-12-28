package app.ledgerline.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.ledgerline.ui.theme.Ledger

/**
 * Ledgerline's own line icons, drawn on a 24-unit grid with a pen-like 1.8 stroke. Hand-made so
 * the app does not wear a stock icon set.
 */
enum class G {
    Today, Timeline, Insights, Goals, You, Ask, Mic, Back, Chevron, Close, Plus, Check, Pause, Play,
    Search, Filter, Wifi, Laptop, Relay, Group, Wallet, Card, Cash, Bank, Bolt, Shield, Bell, Eye,
    EyeOff, Mail, Phone, Watch, Settings, Upi, Spark, Warning, Pencil, Split, Target, Clock, Arrow,
}

@Composable
fun Glyph(g: G, modifier: Modifier = Modifier, size: Dp = 22.dp, color: Color = Ledger.colors.ink, stroke: Float = 1.8f) {
    Canvas(modifier.size(size)) {
        val u = this.size.minDimension / 24f
        val st = Stroke(width = stroke * u, cap = StrokeCap.Round, join = StrokeJoin.Round)
        fun p(vararg pts: Pair<Float, Float>, close: Boolean = false) {
            val path = Path()
            pts.forEachIndexed { i, (x, y) -> if (i == 0) path.moveTo(x * u, y * u) else path.lineTo(x * u, y * u) }
            if (close) path.close()
            drawPath(path, color, style = st)
        }
        fun c(x: Float, y: Float, r: Float, fill: Boolean = false) =
            if (fill) drawCircle(color, r * u, Offset(x * u, y * u)) else drawCircle(color, r * u, Offset(x * u, y * u), style = st)
        fun r(x: Float, y: Float, w: Float, h: Float, rad: Float = 2f) = drawRoundRect(
            color, Offset(x * u, y * u), Size(w * u, h * u), androidx.compose.ui.geometry.CornerRadius(rad * u), style = st,
        )
        fun arc(x: Float, y: Float, w: Float, h: Float, start: Float, sweep: Float) =
            drawArc(color, start, sweep, false, Offset(x * u, y * u), Size(w * u, h * u), style = st)
        when (g) {
            G.Today -> { c(12f, 12f, 8.5f); p(12f to 7.5f, 12f to 12f, 15f to 14f) }
            G.Timeline -> { p(4f to 6f, 20f to 6f); p(4f to 12f, 20f to 12f); p(4f to 18f, 14f to 18f); p(8.5f to 3.5f, 8.5f to 20.5f) }
            G.Insights -> { p(4f to 20f, 20f to 20f); p(6.5f to 16f, 6.5f to 12f); p(11f to 16f, 11f to 7f); p(15.5f to 16f, 15.5f to 10f); p(19.5f to 4.5f, 20f to 4f) }
            G.Goals, G.Target -> { c(12f, 12f, 8.5f); c(12f, 12f, 4.5f); c(12f, 12f, 1f, fill = true) }
            G.You -> { c(12f, 8.5f, 3.8f); arc(4.5f, 14f, 15f, 12f, 200f, 140f) }
            G.Ask -> { r(3.5f, 4.5f, 17f, 12.5f, 4f); p(8f to 17f, 7f to 20.5f, 12f to 17f) }
            G.Mic -> { r(9f, 3f, 6f, 11f, 3f); arc(5.5f, 7f, 13f, 10f, 0f, 180f); p(12f to 17f, 12f to 21f) }
            G.Back -> { p(10f to 5f, 3.5f to 12f, 10f to 19f); p(4f to 12f, 20.5f to 12f) }
            G.Chevron -> p(9f to 5f, 16f to 12f, 9f to 19f)
            G.Close -> { p(6f to 6f, 18f to 18f); p(18f to 6f, 6f to 18f) }
            G.Plus -> { p(12f to 5f, 12f to 19f); p(5f to 12f, 19f to 12f) }
            G.Check -> p(5f to 12.5f, 10f to 17.5f, 19f to 7f)
            G.Pause -> { p(9f to 6f, 9f to 18f); p(15f to 6f, 15f to 18f) }
            G.Play -> p(8f to 5.5f, 18.5f to 12f, 8f to 18.5f, close = true)
            G.Search -> { c(10.5f, 10.5f, 6f); p(15f to 15f, 20f to 20f) }
            G.Filter -> { p(4f to 7f, 20f to 7f); p(7f to 12f, 17f to 12f); p(10f to 17f, 14f to 17f) }
            G.Wifi -> { arc(3f, 6f, 18f, 18f, 225f, 90f); arc(6.5f, 9.5f, 11f, 11f, 225f, 90f); c(12f, 18f, 1.2f, fill = true) }
            G.Laptop -> { r(5f, 5f, 14f, 10f, 1.5f); p(2.5f to 18.5f, 21.5f to 18.5f) }
            G.Relay -> { c(5.5f, 12f, 2.5f); c(18.5f, 6f, 2.5f); c(18.5f, 18f, 2.5f); p(8f to 11f, 16f to 7f); p(8f to 13f, 16f to 17f) }
            G.Group -> { c(9f, 8.5f, 3.2f); arc(2.5f, 14f, 13f, 10f, 200f, 140f); c(17f, 9.5f, 2.5f); arc(14.5f, 15f, 8f, 7f, 230f, 100f) }
            G.Wallet -> { r(3.5f, 6f, 17f, 13f, 2.5f); p(3.5f to 10f, 20.5f to 10f); c(16.5f, 14.5f, 1f, fill = true) }
            G.Card -> { r(3f, 6f, 18f, 12f, 2f); p(3f to 10f, 21f to 10f); p(6.5f to 14.5f, 10f to 14.5f) }
            G.Cash -> { r(2.5f, 7f, 19f, 10f, 1.5f); c(12f, 12f, 2.5f) }
            G.Bank -> { p(3.5f to 9f, 12f to 4f, 20.5f to 9f, close = true); p(6f to 11.5f, 6f to 17f); p(10f to 11.5f, 10f to 17f); p(14f to 11.5f, 14f to 17f); p(18f to 11.5f, 18f to 17f); p(3.5f to 20f, 20.5f to 20f) }
            G.Bolt -> p(13f to 3f, 5.5f to 13.5f, 11.5f to 13.5f, 10.5f to 21f, 18.5f to 10f, 12.5f to 10f, close = true)
            G.Shield -> { p(12f to 3f, 19.5f to 6f, 19f to 12f, 12f to 21f, 5f to 12f, 4.5f to 6f, close = true) }
            G.Bell -> { arc(6f, 4f, 12f, 12f, 180f, 180f); p(6f to 10f, 6f to 15f, 4.5f to 17.5f, 19.5f to 17.5f, 18f to 15f, 18f to 10f); p(10f to 20.5f, 14f to 20.5f) }
            G.Eye -> { arc(2.5f, 5f, 19f, 14f, 200f, 140f); arc(2.5f, 5f, 19f, 14f, 20f, 140f); c(12f, 12f, 2.8f) }
            G.EyeOff -> { arc(2.5f, 5f, 19f, 14f, 200f, 140f); arc(2.5f, 5f, 19f, 14f, 20f, 140f); p(4f to 4f, 20f to 20f) }
            G.Mail -> { r(3f, 5.5f, 18f, 13f, 2f); p(3.5f to 7f, 12f to 13f, 20.5f to 7f) }
            G.Phone -> { r(7f, 2.5f, 10f, 19f, 2.5f); p(10.5f to 18.5f, 13.5f to 18.5f) }
            G.Watch -> { r(6.5f, 6.5f, 11f, 11f, 3.5f); p(9f to 6.5f, 9.5f to 3f, 14.5f to 3f, 15f to 6.5f); p(9f to 17.5f, 9.5f to 21f, 14.5f to 21f, 15f to 17.5f) }
            G.Settings -> { c(12f, 12f, 3f); for (i in 0 until 8) { val a = i * 45.0 * kotlin.math.PI / 180; val x1 = 12f + 6.5f * kotlin.math.cos(a).toFloat(); val y1 = 12f + 6.5f * kotlin.math.sin(a).toFloat(); val x2 = 12f + 9f * kotlin.math.cos(a).toFloat(); val y2 = 12f + 9f * kotlin.math.sin(a).toFloat(); p(x1 to y1, x2 to y2) }; c(12f, 12f, 6.5f) }
            G.Upi -> { p(8f to 4f, 5f to 20f); p(11f to 4f, 8f to 20f, 19f to 12f, close = true) }
            G.Spark -> { p(12f to 3f, 12f to 21f); p(3f to 12f, 21f to 12f); p(6f to 6f, 18f to 18f); p(18f to 6f, 6f to 18f) }
            G.Warning -> { p(12f to 3.5f, 21f to 19.5f, 3f to 19.5f, close = true); p(12f to 9.5f, 12f to 13.5f); c(12f, 16.5f, 0.9f, fill = true) }
            G.Pencil -> { p(4f to 20f, 5f to 15.5f, 15.5f to 5f, 19f to 8.5f, 8.5f to 19f, close = true); p(13f to 7.5f, 16.5f to 11f) }
            G.Split -> { p(12f to 21f, 12f to 12f); p(12f to 12f, 5f to 4f); p(12f to 12f, 19f to 4f); p(5f to 8f, 5f to 4f, 9f to 4f); p(15f to 4f, 19f to 4f, 19f to 8f) }
            G.Clock -> { c(12f, 12f, 8.5f); p(12f to 7f, 12f to 12f, 16f to 12f) }
            G.Arrow -> { p(4f to 12f, 20f to 12f); p(14f to 6f, 20f to 12f, 14f to 18f) }
        }
    }
}
