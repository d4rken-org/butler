package eu.darken.butler.explorer.ui.explorer

import eu.darken.butler.common.debug.logging.log
import eu.darken.butler.explorer.core.ExplorerAwayTracker

/**
 * Re-lists the current folder when the page comes back on screen after [ExplorerAwayTracker]
 * reports it was away long enough.
 *
 * A due refresh is dropped when a load is already running or the listing shows an error (a pull
 * would not retry out of it automatically either), and held back while a selection is active.
 */
class ExplorerAwayRefreshController(
    private val listingState: () -> ListingState,
    private val hasSelection: () -> Boolean,
    private val refresh: () -> Unit,
    private val tag: String,
) {

    enum class ListingState {
        /** No ready state observed yet. */
        Unknown,
        Loading,
        Error,
        Settled,
    }

    private val lock = Any()
    private var shown = false
    private var tracker: ExplorerAwayTracker? = null
    private var pending = false
    private var deferred = false

    fun onPageShown() = synchronized(lock) {
        shown = true
        if (tracker?.onShown() == true) pending = true
        evaluate()
    }

    fun onPageHidden(): Unit = synchronized(lock) {
        shown = false
        tracker?.onHidden()
    }

    /** Called once per distinct workspace instance; a recreated page may already be shown by then. */
    fun onWorkspace(tracker: ExplorerAwayTracker?) = synchronized(lock) {
        this.tracker = tracker
        if (shown && tracker?.onShown() == true) pending = true
        evaluate()
    }

    fun onStateChanged() = synchronized(lock) {
        evaluate()
    }

    private fun evaluate() {
        if (!pending || !shown) return
        when (listingState()) {
            ListingState.Unknown -> Unit
            ListingState.Loading, ListingState.Error -> {
                pending = false
                deferred = false
            }

            ListingState.Settled -> when {
                hasSelection() -> {
                    if (!deferred) log(tag) { "Away refresh deferred, selection is active" }
                    deferred = true
                }

                else -> {
                    log(tag) { if (deferred) "Deferred away refresh fires" else "Away refresh fires" }
                    pending = false
                    deferred = false
                    refresh()
                }
            }
        }
    }
}
