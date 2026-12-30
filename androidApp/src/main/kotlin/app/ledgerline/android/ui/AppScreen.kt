package app.ledgerline.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.ledgerline.android.logic.AppSnapshot
import app.ledgerline.android.system.Onboarding
import app.ledgerline.android.system.PermissionRow
import app.ledgerline.core.MoneyFormat

/**
 * Temporary phone shell used until the ui builder's screens and presenters are merged: it shows
 * the real data (AppSnapshot) and every wiring action (permissions, Gmail, Mac pairing, asking,
 * sharing sign-in) so the app is usable and testable end to end. SEAM: replace the body of
 * [AppScreen] with the ui module's root composable bound to the same [AppSnapshot] and [AppActions].
 */
interface AppActions {
    fun openPermission(step: Onboarding.Step)
    fun connectGmail()
    fun setGmail(on: Boolean)
    fun pairMac(link: String)
    fun ask(text: String)
    fun setRelayAllowed(on: Boolean)
    fun setMacAiOff(off: Boolean)
    fun unpairMac()
    fun pauseCapture()
    fun resumeCapture()
    fun syncNow()
    fun signInToSharing()
}

data class ShellState(
    val permissions: List<PermissionRow> = emptyList(),
    val gmailConfigured: Boolean = false,
    val gmailOn: Boolean = false,
    val gmailNeedsConsent: Boolean = false,
    val relayAllowed: Boolean = false,
    val macAiOff: Boolean = false,
    val paired: Boolean = false,
    val pairMessage: String? = null,
    val askLog: List<String> = emptyList(),
    val sharingConfigured: Boolean = false,
    val sharingSignedIn: Boolean = false,
    val sharingMessage: String? = null,
)

private val Paper = Color(0xFFFBF8F1)
private val Ink = Color(0xFF14231B)
private val Lime = Color(0xFFD7F25C)
private val Tangerine = Color(0xFFF2853A)

@Composable
fun AppScreen(snapshot: AppSnapshot, shell: ShellState, actions: AppActions) {
    MaterialTheme(colorScheme = lightColorScheme(primary = Ink, onPrimary = Paper, background = Paper, surface = Paper, onSurface = Ink, secondary = Lime)) {
        LazyColumn(
            modifier = Modifier.fillMaxSize().background(Paper).padding(horizontal = 18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item { Spacer(Modifier.height(24.dp)) }
            item { TodayCard(snapshot) }
            item { CaptureRow(snapshot, actions) }
            item { Header("Set up capture") }
            items(shell.permissions) { row -> PermissionLine(row) { actions.openPermission(row.step) } }
            item { GmailRow(shell, actions) }
            item { Header("Mac AI") }
            item { MacSection(snapshot, shell, actions) }
            item { Header("Sharing") }
            item { SharingRow(shell, actions) }
            item { Header("Recent") }
            items(snapshot.recent.take(15)) { t ->
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(app.ledgerline.android.logic.ReplicaMapper.merchantName(t.counterparty) ?: "Payment", color = Ink, modifier = Modifier.weight(1f))
                    val sign = if (t.direction == app.ledgerline.core.Direction.CREDIT) "+" else "−"
                    Text(sign + MoneyFormat.rupees(t.amountPaise), fontFamily = FontFamily.Monospace, color = if (sign == "+") Color(0xFF1E7A3E) else Ink)
                }
            }
            item { Spacer(Modifier.height(40.dp)) }
        }
    }
}

@Composable private fun Header(text: String) =
    Text(text, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Ink, modifier = Modifier.padding(top = 14.dp))

@Composable
private fun TodayCard(s: AppSnapshot) {
    val t = s.today
    Column(Modifier.fillMaxWidth().background(Color.White).padding(16.dp)) {
        Text("Safe to spend today", color = Ink)
        Text(
            if (t == null) "…" else MoneyFormat.rupees(t.leftTodayPaise),
            fontSize = 40.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold,
            color = if (t != null && t.overspent) Tangerine else Ink, modifier = Modifier.background(Lime).padding(horizontal = 6.dp),
        )
        if (t != null) {
            Text("Spent ${MoneyFormat.rupees(t.spentTodayPaise)} of ${MoneyFormat.rupees(t.safeToSpendTodayPaise)} · save ${MoneyFormat.rupees(t.saveTodayPaise)} today", color = Ink)
            if (t.streakDays > 0) Text("${t.streakDays}-day save streak", color = Ink)
            t.wins.firstOrNull()?.let { Text(it.message, color = Color(0xFF1E7A3E)) }
        }
        if (s.needsReview > 0) Text("${s.needsReview} to review", color = Tangerine)
    }
}

@Composable
private fun CaptureRow(s: AppSnapshot, a: AppActions) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(if (s.capture.paused) "Capture paused" else "Capture on", color = Ink, modifier = Modifier.weight(1f))
        if (s.capture.paused) Button(onClick = a::resumeCapture) { Text("Resume") } else OutlinedButton(onClick = a::pauseCapture) { Text("Pause 30 min") }
    }
}

@Composable
private fun PermissionLine(row: PermissionRow, onOpen: () -> Unit) {
    val label = when (row.step) {
        Onboarding.Step.ACCESSIBILITY -> "Read UPI payment screens (Accessibility)"
        Onboarding.Step.NOTIFICATIONS_ACCESS -> "Read bank and UPI notifications"
        Onboarding.Step.POST_NOTIFICATIONS -> "Show Ledgerline notifications"
        Onboarding.Step.BATTERY -> "Keep running in the background"
        Onboarding.Step.SAMSUNG_NEVER_SLEEP -> "Samsung: add to Never sleeping apps"
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text((if (row.granted) "✓ " else "○ ") + label, color = Ink, modifier = Modifier.weight(1f))
        if (!row.granted) OutlinedButton(onClick = onOpen) { Text("Open") }
    }
}

@Composable
private fun GmailRow(shell: ShellState, a: AppActions) {
    if (!shell.gmailConfigured) {
        Text("Gmail alerts: not set up in this build", color = Ink)
        return
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Read bank alert emails (read-only)", color = Ink, modifier = Modifier.weight(1f))
        Switch(checked = shell.gmailOn, onCheckedChange = a::setGmail)
    }
    if (shell.gmailOn && shell.gmailNeedsConsent) Button(onClick = a::connectGmail) { Text("Allow Gmail access") }
}

@Composable
private fun MacSection(s: AppSnapshot, shell: ShellState, a: AppActions) {
    var link by remember { mutableStateOf("") }
    var question by remember { mutableStateOf("") }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(s.hub.phone + (if (!s.hub.live && shell.paired) " (last seen)" else ""), color = Ink)
        s.hub.detail?.let { Text(it, color = Color(0xFF5B6B62), fontSize = 12.sp) }
        if (!shell.paired) {
            Text("On the Mac run: wristline pair --app ledgerline, then scan the QR with the camera, or paste the link here.", color = Ink)
            OutlinedTextField(value = link, onValueChange = { link = it }, label = { Text("wristline://pair?...") }, modifier = Modifier.fillMaxWidth())
            Button(onClick = { a.pairMac(link) }, enabled = link.startsWith("wristline://")) { Text("Pair") }
            shell.pairMessage?.let { Text(it, color = Tangerine) }
        } else {
            OutlinedTextField(value = question, onValueChange = { question = it }, label = { Text("Ask about your money") }, modifier = Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { a.ask(question); question = "" }, enabled = question.isNotBlank()) { Text("Ask") }
                OutlinedButton(onClick = a::syncNow) { Text("Sync now") }
            }
            shell.askLog.takeLast(6).forEach { Text(it, color = Ink) }
            s.insights.take(3).forEach { c -> Text("💡 ${c.title}: ${c.body}", color = Ink) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Use my relay when away", color = Ink, modifier = Modifier.weight(1f))
                Switch(checked = shell.relayAllowed, onCheckedChange = a::setRelayAllowed)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Turn off Mac AI (wipes the Mac copy)", color = Ink, modifier = Modifier.weight(1f))
                Switch(checked = shell.macAiOff, onCheckedChange = a::setMacAiOff)
            }
            OutlinedButton(onClick = a::unpairMac) { Text("Forget this Mac") }
        }
    }
}

@Composable
private fun SharingRow(shell: ShellState, a: AppActions) {
    when {
        !shell.sharingConfigured -> Text("Shared expenses: no sharing server set in this build", color = Ink)
        shell.sharingSignedIn -> Text("Signed in to sharing", color = Ink)
        else -> Button(onClick = a::signInToSharing) { Text("Sign in with Google to share expenses") }
    }
    shell.sharingMessage?.let { Text(it, color = Tangerine) }
}
