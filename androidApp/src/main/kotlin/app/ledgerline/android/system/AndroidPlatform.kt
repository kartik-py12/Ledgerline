package app.ledgerline.android.system

import android.Manifest
import android.app.Activity
import android.app.StatusBarManager
import android.app.TimePickerDialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.text.format.DateFormat
import app.ledgerline.capture.a11y.BankMode
import app.ledgerline.capture.tile.BankModeTileService
import app.ledgerline.capture.tile.PauseTileService
import app.ledgerline.ui.Platform
import app.ledgerline.ui.SpeechListener
import app.ledgerline.ui.data.Permission
import app.ledgerline.ui.data.UpiRequest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * The phone's [Platform]: what only Android can do for the shared UI. Framework APIs only, so
 * :appCheck type-checks it locally. Owned by [app.ledgerline.android.MainActivity] (create in
 * onCreate, [release] in onDestroy); the activity passes in what needs AndroidX or R:
 * [openSettingsFor] (permission screens, the POST_NOTIFICATIONS launcher, Gmail consent),
 * [requestMic] (RECORD_AUDIO launcher) and the tile icons.
 */
class AndroidPlatform(
    private val activity: Activity,
    private val openSettingsFor: (Permission) -> Unit,
    private val requestMic: () -> Unit,
    private val tileIcon: Int,
    private val bankTileIcon: Int,
) : Platform {
    private val main = Handler(Looper.getMainLooper())

    // ---- money hand-off, share, copy ------------------------------------------------------------

    /** Ledgerline never moves money: the owner's own UPI app shows payee and amount and asks for the PIN. */
    override fun openUpi(request: UpiRequest): Boolean = UpiLauncher.open(activity, request.deepLink()) == UpiLauncher.Result.Opened

    override fun share(text: String) {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        try { activity.startActivity(Intent.createChooser(send, null)) } catch (e: ActivityNotFoundException) { /* nothing can share */ }
    }

    override fun copy(text: String) {
        activity.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Ledgerline", text))
    }

    override fun openSettings(permission: Permission) = openSettingsFor(permission)

    override fun pickTime(minuteOfDay: Int, onPicked: (Int) -> Unit) {
        TimePickerDialog(activity, { _, h, m -> onPicked(h * 60 + m) }, minuteOfDay / 60, minuteOfDay % 60, DateFormat.is24HourFormat(activity)).show()
    }

    override fun setBankMode(on: Boolean) {
        val r = if (on) BankMode.turnOn(activity) else BankMode.turnOff(activity)
        if (r == BankMode.Result.NEEDS_SETTINGS) openSettingsFor(Permission.ACCESSIBILITY)
    }

    /** Android 13+: the system's "Add tile" prompt; older: Quick Settings edit is manual. */
    override fun requestAddTile() = addTile(PauseTileService::class.java, "Pause capture", tileIcon)
    override fun requestAddBankTile() = addTile(BankModeTileService::class.java, "Bank mode", bankTileIcon)

    private fun addTile(tile: Class<*>, label: String, icon: Int) {
        if (Build.VERSION.SDK_INT < 33) return
        val sbm = activity.getSystemService(StatusBarManager::class.java) ?: return
        sbm.requestAddTileService(
            ComponentName(activity, tile),
            label,
            Icon.createWithResource(activity, icon),
            activity.mainExecutor,
        ) { /* result code: added, already added or dismissed; the capture screen re-reads its state anyway */ }
    }

    // ---- text to speech --------------------------------------------------------------------------

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private val pendingDone = ConcurrentHashMap<String, () -> Unit>()
    private var utterance = 0

    private fun ensureTts(then: () -> Unit) {
        // Still starting up: [then] sees ttsReady false and completes at once rather than hanging.
        if (tts != null) { then(); return }
        tts = TextToSpeech(activity.applicationContext) { status ->
            ttsReady = status == TextToSpeech.SUCCESS
            tts?.language = Locale.forLanguageTag("en-IN")
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) { finish(utteranceId) }
                @Deprecated("Deprecated in Java") override fun onError(utteranceId: String?) { finish(utteranceId) }
                override fun onError(utteranceId: String?, errorCode: Int) { finish(utteranceId) }
            })
            main.post(then)
        }
    }

    private fun finish(id: String?) { id?.let { pendingDone.remove(it) }?.let { cb -> main.post { cb() } } }

    override fun speak(text: String, onDone: () -> Unit) {
        ensureTts {
            val t = tts
            if (!ttsReady || t == null) { onDone(); return@ensureTts }
            val id = "ask-${++utterance}"
            pendingDone[id] = onDone
            if (t.speak(text, TextToSpeech.QUEUE_FLUSH, null, id) != TextToSpeech.SUCCESS) finish(id)
        }
    }

    override fun stopSpeaking() {
        tts?.stop()
        pendingDone.keys.toList().forEach { finish(it) }
    }

    // ---- speech to text (on-device recogniser) ---------------------------------------------------

    private var recognizer: SpeechRecognizer? = null
    private var levels = ArrayDeque(List(LEVELS) { 0.08f })

    override fun startListening(listener: SpeechListener) {
        if (activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestMic()
            listener.onError("Microphone permission needed")
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(activity)) { listener.onError("No speech recogniser on this phone"); return }
        cancelListening()
        levels = ArrayDeque(List(LEVELS) { 0.08f })
        val r = SpeechRecognizer.createSpeechRecognizer(activity)
        recognizer = r
        var heard = ""
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {
                levels.removeFirst(); levels.addLast(((rmsdB + 2f) / 12f).coerceIn(0.05f, 1f))
                listener.onSpeech(heard, "", levels.toList())
            }
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onError(error: Int) { release(r); listener.onError("speech error $error") }
            override fun onResults(results: Bundle?) {
                heard = best(results) ?: heard
                listener.onSpeech(heard, "", levels.toList())
                release(r)
                listener.onEnd()
            }
            override fun onPartialResults(partialResults: Bundle?) {
                best(partialResults)?.let { listener.onSpeech(heard, it, levels.toList()) }
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            // Prefer on-device recognition: the question never leaves the phone before it reaches the Mac.
            .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        r.startListening(intent)
    }

    private fun best(b: Bundle?): String? = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() }

    private fun release(r: SpeechRecognizer) {
        if (recognizer === r) recognizer = null
        r.destroy()
    }

    override fun stopListening() { recognizer?.stopListening() }

    override fun cancelListening() { recognizer?.let { it.cancel(); release(it) } }

    override fun exit() = activity.finish()

    /** Call from Activity.onDestroy. */
    fun release() {
        cancelListening()
        tts?.shutdown()
        tts = null
        pendingDone.clear()
    }

    private companion object {
        const val LEVELS = 24
    }
}
