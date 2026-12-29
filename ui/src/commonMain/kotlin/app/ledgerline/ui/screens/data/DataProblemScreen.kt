package app.ledgerline.ui.screens.data

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.ledgerline.ui.components.LButton
import app.ledgerline.ui.components.MarginNote
import app.ledgerline.ui.components.NoteKind
import app.ledgerline.ui.data.DataState
import app.ledgerline.ui.theme.Ledger
import app.ledgerline.ui.theme.Space

/**
 * "Can't open your data": the phone's encrypted ledger didn't open (the writer's Failed state). Says
 * what is safe (nothing deleted, payments kept aside) and offers Try again; never shows the cause.
 */
@Composable
fun DataProblemScreen(state: DataState, onRetry: () -> Unit) {
    val t = Ledger.type
    Column(Modifier.fillMaxSize().padding(top = 96.dp)) {
        Text("Can't open your data", style = t.display, modifier = Modifier.padding(horizontal = Space.margin))
        Spacer(Modifier.height(14.dp))
        Text(
            if (state == DataState.KEY_UNREADABLE) "The phone wouldn't unlock Ledgerline's key just now. This happens after a restart before you unlock, or while the phone is busy."
            else "Ledgerline couldn't open its ledger on this phone just now.",
            style = t.body, modifier = Modifier.padding(horizontal = Space.margin),
        )
        Spacer(Modifier.height(18.dp))
        MarginNote("Nothing was deleted. Payments seen meanwhile are kept aside and added once it opens.", kind = NoteKind.Info, maxLines = 3)
        Spacer(Modifier.height(28.dp))
        LButton("Try again", onRetry, Modifier.fillMaxWidth().padding(horizontal = Space.margin))
    }
}
