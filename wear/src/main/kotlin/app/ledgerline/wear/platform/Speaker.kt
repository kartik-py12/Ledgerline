package app.ledgerline.wear.platform

import android.content.Context
import android.speech.tts.TextToSpeech
import java.util.Locale

/**
 * On-device text to speech for Ask answers (hub-architecture.md §7: TTS is local, answers arrive as
 * text). English (India) first, falling back to the device default; Hindi when the text is Devanagari.
 */
class Speaker(context: Context) {
    private var ready = false
    private var pending: String? = null
    private val tts: TextToSpeech = TextToSpeech(context.applicationContext) { status ->
        ready = status == TextToSpeech.SUCCESS
        if (ready) pending?.let { speakNow(it) }
        pending = null
    }

    fun speak(text: String) {
        if (text.isBlank()) return
        if (ready) speakNow(text) else pending = text
    }

    private fun speakNow(text: String) {
        val locale = if (text.any { it in '\u0900'..'\u097F' }) Locale.forLanguageTag("hi-IN") else Locale.forLanguageTag("en-IN")
        val ok = tts.isLanguageAvailable(locale) >= TextToSpeech.LANG_AVAILABLE
        tts.language = if (ok) locale else Locale.getDefault()
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "ledgerline-answer")
    }

    fun stop() { tts.stop() }

    fun shutdown() {
        tts.stop()
        tts.shutdown()
    }
}
