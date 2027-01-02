package org.foggyden.pluralware.wear.ui.components

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.ScrollableDefaults
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.gestures.stopScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.Text

/** One screen's button can replace another's in the same place: a double tap must not press both. */
private const val DOUBLE_TAP_MILLIS = 400L

/** The room a list or text needs below it to clear a [PinnedButton]. */
internal val PinnedButtonRoom = 64.dp

/**
 * A screen's main action, along the bottom edge whatever is scrolled above it. The round
 * screen cuts its lower corners off, so the label sits a little above its middle. A swipe
 * that starts on it moves [scrolls], what it covers.
 */
@Composable
internal fun BoxScope.PinnedButton(
    label: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    color: Color = MaterialTheme.colors.primary,
    onColor: Color = MaterialTheme.colors.onPrimary,
    scrolls: ScrollableState? = null,
) {
    val shown = remember { SystemClock.uptimeMillis() }
    Box(
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .fillMaxWidth()
            .height(PinnedButtonRoom)
            // What scrolls under it fades out rather than showing beside it.
            .background(Brush.verticalGradient(0f to Color.Transparent, 0.25f to MaterialTheme.colors.background)),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(0.74f)
                .height(52.dp)
                .clip(RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp))
                .background(if (enabled) color else MaterialTheme.colors.surface)
                .then(if (scrolls != null) Modifier.dragging(scrolls) else Modifier)
                .clickable(enabled = enabled, role = Role.Button) {
                    if (SystemClock.uptimeMillis() - shown >= DOUBLE_TAP_MILLIS) onClick()
                }
                .padding(bottom = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(label, style = MaterialTheme.typography.button, color = if (enabled) onColor else MaterialTheme.colors.onSurfaceVariant, maxLines = 1)
        }
    }
}

/** Not `scrollable`, which takes a tap made while the list still moves as a wish to stop it. */
@Composable
private fun Modifier.dragging(list: ScrollableState): Modifier {
    val fling = ScrollableDefaults.flingBehavior()
    return draggable(
        rememberDraggableState { list.dispatchRawDelta(-it) },
        Orientation.Vertical,
        onDragStarted = { list.stopScroll() },
        onDragStopped = { velocity -> list.scroll { with(fling) { performFling(-velocity) } } },
    )
}
