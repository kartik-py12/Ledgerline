package app.ledgerline.capture.core

/**
 * The single Gmail on/off switch, kept in the capture module's [CaptureState] (review finding 2:
 * the app used to write its own flag that the sync worker never read). The app's "Connect Gmail",
 * the worker, the boot receiver and the capture screen all go through here.
 */
object GmailSwitch {
    fun isOn(store: CaptureStore): Boolean = store.state().gmailEnabled

    /** The owner connected (or re-authorised) Gmail. */
    fun connect(store: CaptureStore): CaptureState = store.updateState { it.copy(gmailEnabled = true, gmailAuthNeeded = false) }

    fun disconnect(store: CaptureStore): CaptureState = store.updateState { it.copy(gmailEnabled = false, gmailAuthNeeded = false) }

    /** Gmail refused the token twice; shown on the capture screen until the owner signs in again. */
    fun authNeeded(store: CaptureStore) {
        if (!store.state().gmailAuthNeeded) store.updateState { it.copy(gmailAuthNeeded = true) }
    }

    fun authOk(store: CaptureStore) {
        if (store.state().gmailAuthNeeded) store.updateState { it.copy(gmailAuthNeeded = false) }
    }

    /**
     * One-time move of the old app-side flag (`ledgerline_settings` / `gmail.enabled`) into this switch,
     * so an owner who connected Gmail before the fix keeps it on.
     */
    fun migrateLegacy(store: CaptureStore, legacyOn: Boolean) {
        if (legacyOn && !store.state().gmailEnabled) connect(store)
    }
}
