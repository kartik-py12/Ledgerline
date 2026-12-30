package app.ledgerline.android.system

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import app.ledgerline.hub.LedgerlineHubClient
import app.ledgerline.ui.SpeechListener
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Listens for as long as the owner likes: only [finish] (Done) or [cancel] ends it, never a pause.
 * The sound goes to Deepgram through the Mac. Without the Mac the phone's own recogniser listens; it
 * stops at every pause, so it is started again and the pieces are joined. Call on the main thread;
 * the microphone permission must be granted.
 */
internal class Listening(private val context: Context, private val hub: LedgerlineHubClient) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var session: Session? = null

    fun start(listener: SpeechListener) {
        cancel()
        session = Session(listener).also { it.start() }
    }

    /** True when the listener's onEnd follows. */
    fun finish(): Boolean = session?.finish() ?: false

    fun cancel() {
        session?.close()
        session = null
    }

    private inner class Session(private val listener: SpeechListener) {
        private var levels = ArrayDeque(List(LEVELS) { 0.08f })
        private var before = "" // heard by a stream that has ended
        private var now = ""
        private var partial = ""
        private var finishing = false
        private var closed = false
        private var job: Job? = null
        private var recognizer: SpeechRecognizer? = null
        @Volatile private var recording = true

        fun start() {
            job = scope.launch {
                hub.hold(HOLD, true)
                try {
                    if (!(hub.isPaired && viaMac())) onPhone()
                } finally {
                    hub.hold(HOLD, false)
                }
            }
        }

        fun finish(): Boolean {
            if (closed) return false
            if (finishing) return true
            finishing = true
            recording = false
            recognizer?.stopListening()
            // The last words normally take well under a second; never leave the owner waiting for them.
            scope.launch { delay(FINISH_MS); end() }
            return true
        }

        fun close() {
            closed = true
            recording = false
            job?.cancel()
            recognizer?.let { it.cancel(); it.destroy() }
            recognizer = null
        }

        private fun end() {
            if (closed) return
            show()
            close()
            if (session === this) session = null
            listener.onEnd()
        }

        private fun fail(message: String) {
            if (closed) return
            show()
            close()
            if (session === this) session = null
            listener.onError(message)
        }

        private fun show() { if (!closed) listener.onSpeech(join(before, now), partial, levels.toList()) }

        private fun level(v: Float) { levels.removeFirst(); levels.addLast(v.coerceIn(0.05f, 1f)); show() }

        /** True when it ran to the end; false when the phone has to listen (on) by itself. */
        private suspend fun viaMac(): Boolean {
            val sound = Channel<ByteArray>(Channel.UNLIMITED)
            // Recording starts at once, so the first words are kept while the Mac opens the stream.
            val mic = scope.launch(Dispatchers.IO) { try { record(sound) } finally { sound.close() } }
            val stream = try { hub.openSpeech(LANGUAGE) } catch (e: Throwable) { mic.cancel(); throw e }
            if (stream == null) { recording = false; mic.cancelAndJoin(); return false }
            val send = scope.launch(Dispatchers.IO) {
                for (chunk in sound) if (!stream.send(chunk)) break
                stream.finish()
            }
            try {
                var last = false
                for (h in stream.heard) { now = h.text; last = h.final; show() }
                if (last || finishing) { end(); return true }
            } finally {
                mic.cancel(); send.cancel(); stream.cancel()
            }
            // The connection dropped half way: keep the words and carry on with the phone's recogniser,
            // which needs the microphone to itself.
            recording = false
            mic.join()
            before = join(before, now); now = ""
            return false
        }

        @SuppressLint("MissingPermission") // AndroidPlatform checks it before start()
        private fun record(out: Channel<ByteArray>) {
            val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val r = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, CHUNK * 4))
            try {
                if (r.state != AudioRecord.STATE_INITIALIZED) return
                r.startRecording()
                val buf = ByteArray(CHUNK)
                while (recording) {
                    val n = r.read(buf, 0, buf.size)
                    if (n <= 0) break
                    out.trySend(buf.copyOf(n - n % 2))
                    val v = loudness(buf, n)
                    scope.launch { level(v) }
                }
            } finally {
                runCatching { r.stop() }
                r.release()
            }
        }

        // ---- the phone's own recogniser --------------------------------------------------------------

        private fun onPhone() {
            if (closed) return
            if (finishing) { end(); return }
            if (!SpeechRecognizer.isRecognitionAvailable(context)) { fail("No speech recogniser on this phone"); return }
            val r = SpeechRecognizer.createSpeechRecognizer(context)
            recognizer = r
            r.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) = level((rmsdB + 2f) / 12f)
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
                override fun onPartialResults(partialResults: Bundle?) { best(partialResults)?.let { partial = it; show() } }
                override fun onResults(results: Bundle?) = next(r, best(results) ?: partial)
                override fun onError(error: Int) = when (error) {
                    // Nothing said for a while: not the owner's Done, so keep listening.
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> next(r, partial)
                    else -> if (closed) Unit else { next(r, partial, again = false); if (!finishing) fail("speech error $error") else Unit }
                }
            })
            r.startListening(
                Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
                    .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    // The question stays on the phone until it goes to the Mac.
                    .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true),
            )
        }

        private fun next(r: SpeechRecognizer, heard: String, again: Boolean = true) {
            if (closed || recognizer !== r) return
            now = join(now, heard); partial = ""
            recognizer = null
            r.destroy()
            if (finishing) end() else { show(); if (again) onPhone() }
        }
    }

    private fun best(b: Bundle?): String? = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() }
    private fun join(a: String, b: String) = listOf(a, b).filter { it.isNotBlank() }.joinToString(" ")

    /** 0..1 from quiet room to loud speech. */
    private fun loudness(pcm: ByteArray, n: Int): Float {
        var sum = 0.0
        for (i in 0 until n - 1 step 2) { val s = (pcm[i].toInt() and 0xff) or (pcm[i + 1].toInt() shl 8); sum += (s * s).toDouble() }
        val db = 20 * log10(sqrt(sum / (n / 2).coerceAtLeast(1)).coerceAtLeast(1.0) / 32768)
        return ((db + 60) / 45).toFloat()
    }

    private companion object {
        const val HOLD = "voice-in"
        const val LEVELS = 24
        const val RATE = 16_000
        const val CHUNK = 3_200 // 100 ms
        const val FINISH_MS = 3_000L
        /** Deepgram's mixed mode: English, Hindi and both in one sentence. */
        const val LANGUAGE = "multi"
    }
}
