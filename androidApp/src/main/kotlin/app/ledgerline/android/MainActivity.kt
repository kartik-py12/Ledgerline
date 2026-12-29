package app.ledgerline.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import app.ledgerline.ui.preview.PreviewCatalog

/** UI stage: shows the Today screen from the preview catalog on sample data. The app builder replaces this. */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val today = PreviewCatalog.screens.first()
        setContent { today.content() }
    }
}
