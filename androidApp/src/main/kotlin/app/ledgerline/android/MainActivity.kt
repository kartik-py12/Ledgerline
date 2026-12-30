package app.ledgerline.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import app.ledgerline.ui.preview.PlaceholderScreen

/** Scaffold placeholder: shows the shared placeholder screen. The app builder replaces this. */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { PlaceholderScreen() }
    }
}
