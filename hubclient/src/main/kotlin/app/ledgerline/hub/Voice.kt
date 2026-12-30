package app.ledgerline.hub

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel

/** Everything heard so far ([text] replaces the last one); [final] once, after [SpeechInput.finish]. */
data class Heard(val text: String, val final: Boolean)

/** PCM16LE mono. */
class SpokenAudio(val sampleRate: Int, val pcm16le: ByteArray)

class SpeechUnavailable(message: String) : Exception(message)

/** One open microphone stream to the Mac. [heard] closes after the final text, or when the connection drops. */
class SpeechInput internal constructor(
    private val channel: Channel<Heard>,
    private val sendAudio: (ByteArray) -> Boolean,
    private val stop: () -> Unit,
    private val drop: () -> Unit,
) {
    val heard: ReceiveChannel<Heard> get() = channel

    /** 16 kHz mono PCM16LE; false when the connection is gone. */
    fun send(pcm16le: ByteArray): Boolean = sendAudio(pcm16le)

    /** The speaker is done: the last words arrive on [heard], then it closes. */
    fun finish() = stop()

    /** Forget it: nothing more is wanted. */
    fun cancel() = drop()
}
