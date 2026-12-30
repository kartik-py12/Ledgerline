package app.ledgerline.android.system

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import app.ledgerline.hub.LedgerlineHubClient
import app.ledgerline.hub.SpokenNumbers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * Reads answers aloud with the Mac's Deepgram voice, played as it arrives. The phone's own voice is
 * the fallback when the Mac or Deepgram can't be reached. Call on the main thread.
 */
internal class Speaker(private val context: Context, private val hub: LedgerlineHubClient) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val main = Handler(Looper.getMainLooper())
    private var job: Job? = null
    private var done: (() -> Unit)? = null

    fun speak(text: String, onDone: () -> Unit) {
        stop()
        if (text.isBlank()) { onDone(); return }
        done = onDone
        job = scope.launch {
            hub.hold(HOLD, true)
            val played = try { playFromMac(text) } finally { hub.hold(HOLD, false) }
            if (played) finished() else onPhone(text)
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        utterance++ // a late callback of the phone's voice no longer counts
        tts?.stop()
        finished()
    }

    fun release() {
        stop()
        scope.cancel()
        tts?.shutdown()
        tts = null
    }

    private fun finished() { done?.let { done = null; it() } }

    /** False when nothing was played. A sound cut short half way is not started again. */
    private suspend fun playFromMac(text: String): Boolean {
        var track: AudioTrack? = null
        var frames = 0
        return try {
            withContext(Dispatchers.IO) {
                try {
                    hub.speak(SpokenNumbers.of(text)).collect { a ->
                        val t = track ?: newTrack(a.sampleRate).also { track = it; it.play() }
                        var at = 0
                        // Non-blocking writes, so stop() is never stuck behind a full buffer.
                        while (at < a.pcm16le.size) {
                            val n = t.write(a.pcm16le, at, a.pcm16le.size - at, AudioTrack.WRITE_NON_BLOCKING)
                            if (n < 0) throw IllegalStateException("audio track error $n")
                            at += n
                            if (n == 0) delay(20)
                        }
                        frames += a.pcm16le.size / 2
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (frames == 0) return@withContext false
                }
                track?.let { drain(it, frames) }
                frames > 0
            }
        } finally {
            track?.let { runCatching { it.pause(); it.flush() }; it.release() }
        }
    }

    private suspend fun drain(t: AudioTrack, frames: Int) {
        t.stop() // plays what is buffered, then stops
        val limit = System.currentTimeMillis() + BUFFER_MS + 1_000
        while (t.playbackHeadPosition < frames && System.currentTimeMillis() < limit) delay(30)
    }

    private fun newTrack(rate: Int): AudioTrack {
        val min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        return AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setBufferSizeInBytes(maxOf(min, rate * 2 * BUFFER_MS / 1000))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
    }

    // ---- the phone's own voice ---------------------------------------------------------------------

    private var tts: TextToSpeech? = null
    private var ready = false
    private var utterance = 0

    private fun onPhone(text: String) {
        val mine = ++utterance
        val say = {
            val t = tts
            if (mine == utterance && (!ready || t == null || t.speak(text, TextToSpeech.QUEUE_FLUSH, null, "ask-$mine") != TextToSpeech.SUCCESS)) finished()
        }
        if (tts != null) { say(); return }
        tts = TextToSpeech(context) { status ->
            ready = status == TextToSpeech.SUCCESS
            tts?.language = Locale.forLanguageTag("en-IN")
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) = ended(utteranceId)
                @Deprecated("Deprecated in Java") override fun onError(utteranceId: String?) = ended(utteranceId)
                override fun onError(utteranceId: String?, errorCode: Int) = ended(utteranceId)
            })
            main.post(say)
        }
    }

    private fun ended(id: String?) { main.post { if (id == "ask-$utterance") finished() } }

    private companion object {
        const val HOLD = "voice-out"
        const val BUFFER_MS = 1_000
    }
}
