package app.ledgerline.wear.platform

import android.app.Activity
import android.content.Intent
import android.speech.RecognizerIntent

/** System voice input (design.md §4.5: "tap for system voice input"); the text goes to the phone. */
object VoiceInput {
    fun intent(prompt: String, language: String = "en-IN"): Intent =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
            .putExtra(RecognizerIntent.EXTRA_PROMPT, prompt)

    /** The best transcript, or null when cancelled / nothing heard. */
    fun result(resultCode: Int, data: Intent?): String? {
        if (resultCode != Activity.RESULT_OK || data == null) return null
        return data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }
    }
}
