package app.ledgerline.android

import android.Manifest
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import app.ledgerline.capture.R as CaptureR
import app.ledgerline.android.system.AndroidPlatform
import app.ledgerline.android.system.ConfirmDialogs
import app.ledgerline.android.system.InviteText
import app.ledgerline.android.system.PairChoice
import app.ledgerline.android.system.GoogleIdTokens
import app.ledgerline.android.system.BalanceCheckActivity
import app.ledgerline.android.system.HeldAnswerNotifier
import app.ledgerline.android.system.Onboarding
import app.ledgerline.android.system.PaymentNotifier
import app.ledgerline.android.watch.WatchPresence
import app.ledgerline.capture.core.GmailSwitch
import app.ledgerline.capture.gmail.GmailSyncWorker
import app.ledgerline.hub.PairResult
import app.ledgerline.hub.PairReview
import app.ledgerline.hub.PairingGate
import app.ledgerline.sync.PaymentNotificationContract
import app.ledgerline.ui.components.Tab
import app.ledgerline.ui.data.Permission
import app.ledgerline.ui.nav.Navigator
import app.ledgerline.ui.nav.Route
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import app.ledgerline.ui.LedgerlineApp as LedgerlineUi

/**
 * Hosts the shared phone UI (:ui [LedgerlineUi]) over the app's repository and [AndroidPlatform],
 * forwards system back to the [Navigator], and handles:
 *  - `wristline://pair?...` from the Mac's QR (scanned with the camera app): after the owner confirms the Mac's id, pairs with the hub;
 *  - `ledgerline://invite/<token>` from a sharing invite: after the owner confirms, signs in to sharing with the invite;
 *  - taps on the new-payment notification and its Split / Not mine actions: opens that payment.
 * CI-only file (androidx.activity, Compose host).
 */
class MainActivity : ComponentActivity() {
    private val app get() = application as LedgerlineApp
    private val graph get() = app.graph
    private val navigator = Navigator()
    private lateinit var platform: AndroidPlatform
    private var pendingInvite: String? = null

    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { graph.repository.invalidate() }
    private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) Toast.makeText(this, "Ledgerline needs the microphone to hear questions. Typing works too.", Toast.LENGTH_LONG).show()
    }

    private val gmailConsent = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        if (app.gmailAuth.onConsentResult(r.data)) GmailSyncWorker.schedule(this)
        graph.repository.invalidate()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        platform = AndroidPlatform(
            this, ::openSettingsFor, { micPermission.launch(Manifest.permission.RECORD_AUDIO) },
            graph.notificationIcon, CaptureR.drawable.ic_tile_bank, graph.hub,
        )

        // System back (and predictive back on Android 13+) goes to the in-app stack while it has somewhere to go.
        val back = onBackPressedDispatcher.addCallback(this, enabled = false) { navigator.back() }
        lifecycleScope.launch { combine(navigator.stack, navigator.overlay) { _, _ -> navigator.canGoBack }.collect { back.isEnabled = it } }

        handle(intent)
        setContent {
            LedgerlineUi(graph.repository, platform, reducedMotion = systemReducedMotion(), navigator = navigator)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    override fun onResume() {
        super.onResume()
        graph.hub.hold("foreground", true)
        GmailSyncWorker.now(this)
        graph.writer.retryOpen() // the ledger may have failed to open (Keystore locked); try again
        lifecycleScope.launch {
            graph.controller.refresh()
            graph.env.watchReachable = WatchPresence.reachable(this@MainActivity)
            graph.sharingBridge.refresh()
            graph.repository.invalidate() // permissions may have changed in Settings
        }
    }

    override fun onPause() {
        graph.hub.hold("foreground", false)
        super.onPause()
    }

    override fun onDestroy() {
        platform.release()
        super.onDestroy()
    }

    /** Animator duration scale 0 (Settings > Accessibility > Remove animations) means reduced motion. */
    private fun systemReducedMotion(): Boolean =
        Settings.Global.getFloat(contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f

    private fun openSettingsFor(p: Permission) {
        when (p) {
            Permission.NOTIFICATIONS -> Onboarding.open(this, Onboarding.Step.NOTIFICATIONS_ACCESS)
            Permission.ACCESSIBILITY -> Onboarding.open(this, Onboarding.Step.ACCESSIBILITY)
            Permission.BATTERY -> {
                Onboarding.open(this, Onboarding.Step.BATTERY)
                if (Onboarding.isSamsung()) Toast.makeText(this, "Also add Ledgerline to Never sleeping apps in Device care.", Toast.LENGTH_LONG).show()
            }
            Permission.POST_NOTIFICATIONS -> if (android.os.Build.VERSION.SDK_INT >= 33) notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            Permission.GMAIL -> connectGmail()
        }
    }

    private fun connectGmail() {
        if (graph.config.googleServerClientId.isBlank()) {
            Toast.makeText(this, "Gmail capture isn't configured in this build.", Toast.LENGTH_LONG).show()
            return
        }
        GmailSwitch.connect(app.captureStore) // the switch the Gmail worker and boot receiver read
        lifecycleScope.launch {
            val pi = runCatching { app.gmailAuth.consentIntent() }.getOrNull()
            if (pi != null) gmailConsent.launch(IntentSenderRequest.Builder(pi.intentSender).build())
            else { GmailSyncWorker.schedule(this@MainActivity); graph.repository.invalidate() }
        }
    }

    private fun handle(intent: Intent?) {
        intent ?: return
        val data = intent.data
        val action = intent.action ?: ""
        when {
            data != null && data.scheme == "wristline" && data.host == "pair" -> pairMac(data.toString())
            data != null && data.scheme == "ledgerline" && data.host == "invite" -> {
                // Review finding 5: an invite link never joins on its own; the owner confirms first.
                val code = InviteText.code(data.lastPathSegment) ?: return
                lifecycleScope.launch {
                    val preview = graph.sharing?.let { s -> runCatching { s.previewInvite(code) }.getOrNull() }
                    if (preview != null && !preview.valid) {
                        Toast.makeText(this@MainActivity, InviteText.INVALID, Toast.LENGTH_LONG).show()
                    } else {
                        ConfirmDialogs.invite(this@MainActivity, preview) {
                            pendingInvite = code
                            signInToSharing()
                        }
                    }
                }
            }
            action == BalanceCheckActivity.ACTION_ACCOUNTS || action == BalanceCheckActivity.ACTION_CAPTURE -> {
                navigator.replaceAll(Route.Root(Tab.Today))
                navigator.push(if (action == BalanceCheckActivity.ACTION_CAPTURE) Route.Capture else Route.Accounts)
            }
            action == HeldAnswerNotifier.ACTION_ASK -> navigator.openOverlay()
            action in setOf(PaymentNotifier.ACTION_OPEN, PaymentNotificationContract.ACTION_SPLIT, PaymentNotificationContract.ACTION_NOT_MINE) -> {
                val txnId = intent.getStringExtra(PaymentNotificationContract.EXTRA_TXN_ID) ?: return
                graph.notifier?.cancel(txnId)
                navigator.replaceAll(Route.Root(Tab.Timeline))
                // A kept id: the payment may have merged into another since the notification went up.
                lifecycleScope.launch {
                    val id = runCatching { graph.writer.read { it.ledger.resolve(txnId)?.id } }.getOrNull() ?: txnId
                    navigator.push(Route.Txn(id))
                }
            }
        }
    }

    /**
     * A pairing link never pairs on its own (review finding 5): [PairingGate] refuses addresses outside
     * the home network (unless the relay is on) and the owner confirms the Mac's id, "Replace <Mac>?"
     * when one is paired. Mac AI is never turned back on by a link, only by the owner's choice here.
     */
    private fun pairMac(link: String) {
        val review = PairingGate.review(link, graph.hub.pairedMac, graph.settings.relayAllowed, graph.settings.macAiOff, System.currentTimeMillis())
        when (review) {
            is PairReview.Refused -> Toast.makeText(this, review.reason, Toast.LENGTH_LONG).show()
            is PairReview.Confirm -> ConfirmDialogs.pair(this, review) { choice -> doPair(link, choice) }
        }
    }

    private fun doPair(link: String, choice: PairChoice) {
        Toast.makeText(this, "Pairing with your Mac…", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            when (val r = graph.hub.pairWithQr(link)) {
                is PairResult.Paired -> {
                    if (choice == PairChoice.PAIR_AND_TURN_ON_AI) graph.settings.macAiOff = false
                    Toast.makeText(this@MainActivity, "Paired with ${r.macName}", Toast.LENGTH_SHORT).show()
                    if (!graph.settings.macAiOff) graph.controller.syncNow()
                }
                is PairResult.Failed -> Toast.makeText(this@MainActivity, r.reason, Toast.LENGTH_LONG).show()
            }
            graph.repository.invalidate()
        }
    }

    private fun signInToSharing() {
        val sharing = graph.sharing ?: return
        lifecycleScope.launch {
            val invite = pendingInvite
            if (sharing.isSignedIn) {
                if (invite != null) runCatching { sharing.acceptInvite(invite) }.onSuccess { pendingInvite = null }
            } else {
                when (val r = GoogleIdTokens(graph.config.googleServerClientId).signIn(this@MainActivity)) {
                    is GoogleIdTokens.Result.Token -> runCatching { sharing.signInWithGoogle(r.idToken, invite) }
                        .onSuccess { pendingInvite = null; graph.outbox?.flush() }
                        .onFailure { e -> Toast.makeText(this@MainActivity, e.message ?: "Sign-in failed", Toast.LENGTH_LONG).show() }
                    is GoogleIdTokens.Result.Failed -> Toast.makeText(this@MainActivity, r.reason, Toast.LENGTH_LONG).show()
                }
            }
            graph.sharingBridge.refresh()
            graph.repository.invalidate()
        }
    }

    companion object {
        /** Opens one of the app's own pages ([BalanceCheckActivity]'s actions). */
        fun openPage(context: Context, action: String): Intent =
            Intent(context, MainActivity::class.java).setAction(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)

        /** The intent a notification uses to open one payment ([PaymentNotifier], [HeldAnswerNotifier]). */
        fun openTxn(context: Context, txnId: String, action: String): Intent =
            Intent(context, MainActivity::class.java)
                .setAction(action)
                .putExtra(PaymentNotificationContract.EXTRA_TXN_ID, txnId)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    }
}
