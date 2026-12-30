package app.ledgerline.ui.preview

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Screens rendered to docs/screenshots by :desktopPreview (`./gradlew :desktopPreview:renderScreens`).
 * The UI builder replaces the placeholder entry with real screens; each entry becomes <id>.png.
 */
data class PreviewScreen(
    val id: String,
    val widthDp: Int = 412,
    val heightDp: Int = 915,
    val content: @Composable () -> Unit,
)

object PreviewCatalog {
    val screens: List<PreviewScreen> = listOf(
        PreviewScreen(id = "00-placeholder") { PlaceholderScreen() },
    )
}

private val Paper = Color(0xFFFBF8F1)
private val Ink = Color(0xFF13261C)
private val Lime = Color(0xFFD7F75B)

@Composable
fun PlaceholderScreen() {
    Box(Modifier.fillMaxSize().background(Paper).padding(24.dp), contentAlignment = Alignment.Center) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Ledgerline", color = Ink, fontSize = 32.sp)
            Box(Modifier.background(Lime).padding(horizontal = 12.dp, vertical = 4.dp)) {
                Text("₹1,240 safe to spend today", color = Ink, fontSize = 18.sp)
            }
            Text("scaffold placeholder", color = Ink.copy(alpha = 0.6f), fontSize = 14.sp)
        }
    }
}
