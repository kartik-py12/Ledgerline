package app.ledgerline.capture.a11y

/**
 * Reads the text of one window that puts none in the accessibility tree ([ScreenPicture] on a phone).
 * The app supplies it through CaptureHost, so the service itself needs no Google library.
 */
interface WindowTextReader {
    /**
     * [stillAllowed] is asked again right before anything is read, because the screen may have moved
     * on to a PIN page meanwhile. [done] gets the text, or null.
     */
    fun read(windowId: Int, stillAllowed: () -> Boolean, done: (String?) -> Unit)
    fun close()
}
