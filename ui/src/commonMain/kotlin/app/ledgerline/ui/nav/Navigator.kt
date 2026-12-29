package app.ledgerline.ui.nav

import app.ledgerline.ui.components.Tab
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Every destination. Tabs are roots; the rest are pushed on top of the current tab. */
sealed interface Route {
    data class Root(val tab: Tab) : Route
    data class Txn(val id: String) : Route
    data class Group(val id: String) : Route
    data object Accounts : Route
    data object Bills : Route
    data object Capture : Route
    data object Settings : Route
    data object Onboarding : Route
}

/**
 * A tiny back stack (no navigation library): bottom-bar switches reset to that tab's root, pushes
 * stack on top, back pops. The Android activity forwards the system back to [back].
 */
class Navigator(start: Route = Route.Root(Tab.Today)) {
    private val _stack = MutableStateFlow(listOf(start))
    val stack: StateFlow<List<Route>> = _stack.asStateFlow()
    val current: Route get() = _stack.value.last()

    private val _overlay = MutableStateFlow(false)
    /** The Ask sheet over whatever screen is showing; system back closes it first. */
    val overlay: StateFlow<Boolean> = _overlay.asStateFlow()
    fun openOverlay() { _overlay.value = true }
    fun closeOverlay() { _overlay.value = false }

    /** True when [back] would do something (the activity enables its back callback on this). */
    val canGoBack: Boolean get() = _overlay.value || _stack.value.size > 1

    /** The tab whose bar item is lit (the root under any pushed screens). */
    val tab: Tab? get() = (_stack.value.firstOrNull() as? Route.Root)?.tab

    fun switchTab(tab: Tab) { _stack.value = listOf(Route.Root(tab)) }
    fun push(r: Route) { if (current != r) _stack.value = _stack.value + r }
    fun replaceAll(r: Route) { _stack.value = listOf(r) }

    /** Closes the Ask sheet, else pops one screen; false when already at a root (the activity then finishes). */
    fun back(): Boolean {
        if (_overlay.value) { _overlay.value = false; return true }
        val s = _stack.value
        if (s.size <= 1) return false
        _stack.value = s.dropLast(1)
        return true
    }
}
