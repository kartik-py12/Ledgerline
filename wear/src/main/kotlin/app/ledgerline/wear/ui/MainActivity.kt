package app.ledgerline.wear.ui

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.wear.compose.material3.MaterialTheme
import app.ledgerline.wear.R
import app.ledgerline.wear.data.WatchGraph
import app.ledgerline.wear.face.LocalWatchFonts
import app.ledgerline.wear.face.WatchFonts
import app.ledgerline.wear.platform.Speaker

/** The watch app. Tiles and complications open it with [EXTRA_SCREEN] ("quickadd", "ask", "capture", "today"). */
class MainActivity : ComponentActivity() {
    private val startScreen = mutableStateOf<String?>(null)
    private var speaker: Speaker? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        startScreen.value = intent?.getStringExtra(EXTRA_SCREEN)
        val store = WatchGraph.store(this)
        val tts = Speaker(this).also { speaker = it }
        setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalWatchFonts provides fonts) {
                    WearApp(store = store, speaker = tts, deepLink = startScreen.value, onDeepLinkHandled = { startScreen.value = null })
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        startScreen.value = intent.getStringExtra(EXTRA_SCREEN)
    }

    override fun onDestroy() {
        speaker?.shutdown()
        speaker = null
        super.onDestroy()
    }

    companion object {
        const val EXTRA_SCREEN = "app.ledgerline.wear.extra.SCREEN"

        /** The bundled OFL fonts (design.md §1.3): Bricolage Grotesque, Instrument Sans, JetBrains Mono. */
        val fonts = WatchFonts(
            display = FontFamily(Font(R.font.bricolage_600, FontWeight.SemiBold), Font(R.font.bricolage_700, FontWeight.Bold)),
            body = FontFamily(
                Font(R.font.instrument_sans_400, FontWeight.Normal),
                Font(R.font.instrument_sans_500, FontWeight.Medium),
                Font(R.font.instrument_sans_600, FontWeight.SemiBold),
            ),
            mono = FontFamily(
                Font(R.font.jetbrains_mono_500, FontWeight.Medium),
                Font(R.font.jetbrains_mono_600, FontWeight.SemiBold),
                Font(R.font.jetbrains_mono_700, FontWeight.Bold),
            ),
        )
    }
}
