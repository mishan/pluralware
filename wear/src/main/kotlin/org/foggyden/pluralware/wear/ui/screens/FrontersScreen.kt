package org.foggyden.pluralware.wear.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.ScalingLazyListAnchorType
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material.Chip
import androidx.wear.compose.material.ChipDefaults
import androidx.wear.compose.material.CircularProgressIndicator
import androidx.wear.compose.material.Icon
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.PositionIndicator
import androidx.wear.compose.material.Text
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import org.foggyden.pluralware.shared.repository.PluralKitRepository
import org.foggyden.pluralware.shared.settings.SettingsStore
import org.foggyden.pluralware.wear.ui.LocalClock
import org.foggyden.pluralware.wear.ui.LocalDimmed
import org.foggyden.pluralware.wear.ui.components.EmptyScreen
import org.foggyden.pluralware.wear.ui.components.ErrorScreen
import org.foggyden.pluralware.wear.ui.components.FronterRow
import org.foggyden.pluralware.wear.ui.components.LoadingScreen
import org.foggyden.pluralware.wear.ui.components.PinnedButton
import org.foggyden.pluralware.wear.ui.components.PinnedButtonRoom
import org.foggyden.pluralware.shared.ui.relativeTo
import org.foggyden.pluralware.shared.ui.state.FronterStreak
import org.foggyden.pluralware.shared.ui.state.FrontersState
import org.foggyden.pluralware.shared.ui.state.UiState
import org.foggyden.pluralware.shared.ui.viewmodel.FrontersViewModel

@Composable
fun FrontersScreen(
    repository: PluralKitRepository,
    settingsStore: SettingsStore,
    onChangeFronter: () -> Unit,
    onOpenHistory: () -> Unit,
    onSignOut: () -> Unit,
) {
    val vm: FrontersViewModel = viewModel(
        factory = FrontersViewModel.Factory(repository, settingsStore),
    )
    val state by vm.state.collectAsState()
    val intervalSeconds by vm.refreshIntervalSeconds.collectAsState()
    val lifecycleOwner = LocalLifecycleOwner.current

    val dimmed = LocalDimmed.current

    // Refresh whenever the screen becomes visible (screen wake / app foreground /
    // returning to this destination), then poll on the configured interval while
    // visible. repeatOnLifecycle cancels the loop when the app is left, and dimming
    // does too: nobody's looking, though news from the phone is still fetched.
    LaunchedEffect(lifecycleOwner, intervalSeconds, dimmed) {
        if (dimmed) return@LaunchedEffect
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            vm.poll()
            val seconds = intervalSeconds
            if (seconds > 0) {
                while (isActive) {
                    delay(seconds * 1000L)
                    vm.poll()
                }
            }
        }
    }

    when (val s = state) {
        UiState.Loading -> LoadingScreen()
        is UiState.Error -> ErrorScreen(s, onRetry = vm::load, onSignOut = onSignOut)
        is UiState.Content -> FrontersContent(
            state = s.value,
            onRefresh = vm::refresh,
            onChangeFronter = onChangeFronter,
            onOpenHistory = onOpenHistory,
        )
    }
}

@Composable
private fun FrontersContent(
    state: FrontersState,
    onRefresh: () -> Unit,
    onChangeFronter: () -> Unit,
    onOpenHistory: () -> Unit,
) {
    val switch = state.switch
    // No registered switches at all on this system — special-case onboarding feel.
    if (switch == null) {
        EmptyScreen(
            title = "No switches yet",
            body = "Tap below to log your first switch.",
            actionLabel = "Switch in",
            onAction = onChangeFronter,
        )
        return
    }

    val listState = rememberScalingLazyListState(initialCenterItemIndex = 0)
    // Returning from the picker pops back to this destination, so the list
    // state is preserved — including scroll position. After a new switch
    // (either one we just registered, or one another client pushed), snap
    // back to the top so the fresh fronter is the first thing you see.
    LaunchedEffect(switch.uuid) {
        listState.animateScrollToItem(0)
    }
    Box(modifier = Modifier.fillMaxSize()) {
        ScalingLazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 8.dp),
            state = listState,
            // From the top rather than the middle, so two fronters fit above the button on a large watch.
            autoCentering = null,
            contentPadding = PaddingValues(top = 24.dp, bottom = PinnedButtonRoom),
            anchorType = ScalingLazyListAnchorType.ItemCenter,
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.Top),
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = when {
                            state.refreshFailed -> "Couldn't refresh"
                            switch.isSwitchOut -> "Nobody fronting"
                            else -> "Fronting now"
                        },
                        style = MaterialTheme.typography.caption1,
                        color = if (state.refreshFailed) MaterialTheme.colors.error else MaterialTheme.colors.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.width(6.dp))
                    RefreshControl(refreshing = state.refreshing, onClick = onRefresh)
                }
            }

            if (switch.isSwitchOut) {
                item {
                    Text(
                        text = "Switched out " + switch.timestamp.relativeTo(LocalClock.current.instant()),
                        style = MaterialTheme.typography.body2,
                        color = MaterialTheme.colors.onBackground,
                        textAlign = TextAlign.Center,
                    )
                }
            } else {
                items(switch.members, key = { it.uuid }) { member ->
                    val streak = state.streaks[member.uuid]
                        ?: FronterStreak(since = switch.timestamp, truncated = false)
                    FronterRow(member, streak)
                }
            }

            item {
                Chip(
                    onClick = onOpenHistory,
                    modifier = Modifier.fillMaxWidth(),
                    label = {
                        Text(
                            text = "Recent switches",
                            style = MaterialTheme.typography.button,
                        )
                    },
                    colors = ChipDefaults.secondaryChipColors(),
                )
            }
        }
        PositionIndicator(scalingLazyListState = listState)
        PinnedButton("Switch", onClick = onChangeFronter, scrolls = listState)
    }
}

/**
 * Manual refresh affordance in the home header. Swaps to a spinner (and stops
 * accepting taps) while a refresh is in flight.
 */
@Composable
private fun RefreshControl(refreshing: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(28.dp)
            .clip(CircleShape)
            .clickable(enabled = !refreshing, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (refreshing) {
            CircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                strokeWidth = 2.dp,
                indicatorColor = MaterialTheme.colors.primary,
                trackColor = MaterialTheme.colors.surface,
            )
        } else {
            Icon(
                imageVector = Icons.Default.Refresh,
                contentDescription = "Refresh",
                tint = MaterialTheme.colors.primary,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}
