package app.ledgerline.android

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.lifecycleScope
import app.ledgerline.android.logic.AppSnapshot
import app.ledgerline.android.system.GoogleIdTokens
import app.ledgerline.android.system.Onboarding
import app.ledgerline.android.ui.AppActions
import app.ledgerline.android.ui.AppScreen
import app.ledgerline.android.ui.ShellState
import app.ledgerline.capture.gmail.GmailSyncWorker
import app.ledgerline.hub.AskEvent
import app.ledgerline.hub.AskMode
import app.ledgerline.hub.PairResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Hosts the phone UI and handles the two deep links:
 *  - `wristline://pair?...` from the Mac's QR (scanned with the camera app): pairs with the hub;
 *  - `ledgerline://invite/<token>` from a sharing invite: signs in to sharing with the invite.
 * CI-only file (androidx.activity, Compose).
 */
class MainActivity : ComponentActivity() {
    private val app get() = application as LedgerlineApp
    private val graph get() = app.graph
    private val shell = MutableStateFlow(ShellState())
    private var pendingInvite: String? = null

    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { refreshShell() }

    private val gmailConsent = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        val ok = app.gmailAuth.onConsentResult(r.data)
        if (ok) GmailSyncWorker.schedule(this)
        refreshShell()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handle(intent)
        setContent {
            val snap: AppSnapshot by graph.controller.snapshot.collectAsState()
            val s: ShellState by shell.collectAsState()
            AppScreen(snap, s, actions)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    override fun onResume() {
        super.onResume()
        refreshShell()
        graph.hub.hold("foreground", true)
        lifecycleScope.launch { graph.controller.refresh() }
    }

    override fun onPause() {
        graph.hub.hold("foreground", false)
        super.onPause()
    }

    private fun refreshShell() {
        val g = graph
        shell.update {
            it.copy(
                permissions = Onboarding.status(this),
                gmailConfigured = g.config.googleServerClientId.isNotBlank(),
                gmailOn = g.settings.gmailEnabled,
                gmailNeedsConsent = app.gmailAuth.needsConsent,
                relayAllowed = g.settings.relayAllowed,
                macAiOff = g.settings.macAiOff,
                paired = g.hub.isPaired,
                sharingConfigured = g.sharing != null,
                sharingSignedIn = g.sharing?.isSignedIn == true,
            )
        }
    }

    private fun handle(intent: Intent?) {
        val data = intent?.data ?: return
        when {
            data.scheme == "wristline" && data.host == "pair" -> actions.pairMac(data.toString())
            data.scheme == "ledgerline" && data.host == "invite" -> {
                pendingInvite = data.lastPathSegment
                actions.signInToSharing()
            }
        }
    }

    private val actions = object : AppActions {
        override fun openPermission(step: Onboarding.Step) {
            if (step == Onboarding.Step.POST_NOTIFICATIONS && android.os.Build.VERSION.SDK_INT >= 33) {
                notificationPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            } else Onboarding.open(this@MainActivity, step)
        }

        override fun connectGmail() {
            lifecycleScope.launch {
                val pi = runCatching { app.gmailAuth.consentIntent() }.getOrNull()
                if (pi != null) gmailConsent.launch(IntentSenderRequest.Builder(pi.intentSender).build())
                else { GmailSyncWorker.schedule(this@MainActivity); refreshShell() }
            }
        }

        override fun setGmail(on: Boolean) {
            graph.settings.gmailEnabled = on
            if (on) connectGmail() else GmailSyncWorker.cancel(this@MainActivity)
            refreshShell()
        }

        override fun pairMac(link: String) {
            shell.update { it.copy(pairMessage = "Pairing…") }
            lifecycleScope.launch {
                when (val r = graph.hub.pairWithQr(link)) {
                    is PairResult.Paired -> {
                        shell.update { it.copy(pairMessage = null) }
                        graph.controller.syncNow()
                    }
                    is PairResult.Failed -> shell.update { it.copy(pairMessage = r.reason) }
                }
                refreshShell()
            }
        }

        override fun ask(text: String) {
            lifecycleScope.launch {
                shell.update { it.copy(askLog = it.askLog + "You: $text") }
                graph.controller.ask(text, AskMode.TEXT).collect { ev ->
                    val line = when (ev) {
                        is AskEvent.Queued -> null
                        is AskEvent.Progress -> null
                        is AskEvent.Answered -> "Mac: " + ev.answer.display.title + " — " + ev.answer.speech
                        is AskEvent.Failed -> "Couldn't ask (${ev.code})"
                    }
                    if (line != null) shell.update { it.copy(askLog = it.askLog + line) }
                }
            }
        }

        override fun setRelayAllowed(on: Boolean) { graph.settings.relayAllowed = on; refreshShell() }

        override fun setMacAiOff(off: Boolean) {
            lifecycleScope.launch {
                if (off) {
                    val receipt = graph.hub.turnOffMacAi()
                    graph.settings.macAiOff = true
                    shell.update { it.copy(askLog = it.askLog + (receipt?.let { r -> "Mac AI off: ${r.files} files deleted on the Mac" } ?: "Mac AI off (the Mac will wipe its copy when it next connects)")) }
                    graph.hub.disconnect()
                } else {
                    graph.settings.macAiOff = false
                    graph.controller.syncNow()
                }
                refreshShell()
            }
        }

        override fun unpairMac() { lifecycleScope.launch { graph.hub.unpair(); refreshShell() } }
        override fun pauseCapture() = graph.controller.pauseCapture(30)
        override fun resumeCapture() = graph.controller.resumeCapture()
        override fun syncNow() { lifecycleScope.launch { graph.controller.syncNow() } }

        override fun signInToSharing() {
            val sharing = graph.sharing ?: return
            lifecycleScope.launch {
                val invite = pendingInvite
                if (sharing.isSignedIn) {
                    if (invite != null) runCatching { sharing.acceptInvite(invite) }.onSuccess { pendingInvite = null }
                    refreshShell(); return@launch
                }
                when (val r = GoogleIdTokens(graph.config.googleServerClientId).signIn(this@MainActivity)) {
                    is GoogleIdTokens.Result.Token -> runCatching { sharing.signInWithGoogle(r.idToken, invite) }
                        .onSuccess { pendingInvite = null; shell.update { s -> s.copy(sharingMessage = null) }; graph.outbox?.flush() }
                        .onFailure { e -> shell.update { s -> s.copy(sharingMessage = e.message ?: "Sign-in failed") } }
                    is GoogleIdTokens.Result.Failed -> shell.update { s -> s.copy(sharingMessage = r.reason) }
                }
                refreshShell()
            }
        }
    }
}
