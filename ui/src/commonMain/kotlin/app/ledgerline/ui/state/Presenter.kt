package app.ledgerline.ui.state

import app.ledgerline.ui.data.LedgerRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * A ViewModel-like state holder in plain Kotlin: it rebuilds its [state] whenever the repository's
 * version moves (and on [refresh]). A build that throws becomes [errorState], so one bad read never
 * crashes a screen. The Android app can wrap one in an AndroidX ViewModel and bind real data.
 */
abstract class Presenter<S>(protected val repo: LedgerRepository, protected val scope: CoroutineScope, initial: S) {
    private val _state = MutableStateFlow(initial)
    val state: StateFlow<S> = _state.asStateFlow()

    private var started = false

    /** Starts following the repository. Called once by the screen host (or a test). */
    fun start(): Presenter<S> {
        if (started) return this
        started = true
        scope.launch { repo.version.collect { refresh() } }
        return this
    }

    fun refresh() {
        _state.value = try { build() } catch (e: Throwable) { errorState(e) }
    }

    protected abstract fun build(): S
    protected abstract fun errorState(e: Throwable): S
}
