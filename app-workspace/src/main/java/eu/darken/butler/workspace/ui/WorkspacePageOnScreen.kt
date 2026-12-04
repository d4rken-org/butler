package eu.darken.butler.workspace.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.awaitCancellation

/**
 * Whether this workspace page is actually visible to the user, not merely composed.
 *
 * Providers set it to false for pager pages outside the viewport, layers covered by another
 * workspace, and offscreen preview captures.
 */
val LocalWorkspacePageOnScreen = compositionLocalOf { true }

/**
 * Calls [onShown] whenever the page becomes shown and [onHidden] whenever it stops being shown,
 * exactly once per [onShown]. Shown means [LocalWorkspacePageOnScreen] is true and the lifecycle is
 * at least RESUMED; leaving composition counts as hidden.
 */
@Composable
fun WorkspacePageShownEffect(
    onShown: () -> Unit,
    onHidden: () -> Unit,
) {
    val onScreen = LocalWorkspacePageOnScreen.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentOnShown by rememberUpdatedState(onShown)
    val currentOnHidden by rememberUpdatedState(onHidden)
    LaunchedEffect(onScreen, lifecycleOwner) {
        if (!onScreen) return@LaunchedEffect
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            currentOnShown()
            try {
                awaitCancellation()
            } finally {
                currentOnHidden()
            }
        }
    }
}
