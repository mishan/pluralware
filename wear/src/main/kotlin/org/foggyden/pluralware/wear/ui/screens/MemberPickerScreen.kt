package org.foggyden.pluralware.wear.ui.screens

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.ScalingLazyListAnchorType
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material.Chip
import androidx.wear.compose.material.ChipDefaults
import androidx.wear.compose.material.CircularProgressIndicator
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.PositionIndicator
import androidx.wear.compose.material.Text
import androidx.wear.compose.material.dialog.Dialog
import org.foggyden.pluralware.shared.model.Member
import org.foggyden.pluralware.shared.repository.PluralKitRepository
import org.foggyden.pluralware.shared.ui.state.MemberGroup
import org.foggyden.pluralware.shared.ui.state.PickerState
import org.foggyden.pluralware.shared.ui.state.UiState
import org.foggyden.pluralware.shared.ui.viewmodel.PickerViewModel
import org.foggyden.pluralware.wear.ui.HiddenWhenDimmed
import org.foggyden.pluralware.wear.ui.buzz
import org.foggyden.pluralware.wear.ui.components.ErrorScreen
import org.foggyden.pluralware.wear.ui.components.LoadingScreen
import org.foggyden.pluralware.wear.ui.components.MemberChip
import org.foggyden.pluralware.wear.ui.components.PinnedButton
import org.foggyden.pluralware.wear.ui.components.PinnedButtonRoom

/** Long enough to notice a wrong name; until then nobody hears of the switch. */
private const val UNDO_MILLIS = 5_000L

/** The longest the watch is kept awake to send a switch and hear back. */
private const val SEND_MILLIS = 30_000L

@Composable
fun MemberPickerScreen(
    repository: PluralKitRepository,
    onDone: () -> Unit,
    onSignOut: () -> Unit,
    /** The picker was asked for with this one open: [onStartOver] with who's fronting now, or [onKept]. */
    askedAgain: Boolean = false,
    onStartOver: () -> Unit = {},
    onKept: () -> Unit = {},
) {
    val vm: PickerViewModel = viewModel(factory = PickerViewModel.Factory(repository))
    val state by vm.state.collectAsState()

    LaunchedEffect(Unit) {
        vm.doneEvents.collect { onDone() }
    }
    LaunchedEffect(askedAgain, state.submitting, state.canUndo) {
        when {
            !askedAgain || state.submitting || state.canUndo -> {}
            // A switch that didn't get through still has to be seen.
            state.unsent != null -> onKept()
            else -> onStartOver()
        }
    }
    val context = LocalContext.current
    val awake = remember {
        context.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "pluralware:switch")
    }
    LaunchedEffect(Unit) {
        vm.outcomes.collect {
            context.buzz(logged = it)
            if (awake.isHeld) awake.release()
        }
    }
    // The wrist is down or the app was left: that's no undo, and the watch may sleep before it's sent.
    val lookedAway = {
        if (vm.state.value.canUndo) awake.acquire(SEND_MILLIS)
        vm.sendPending()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { lookedAway() }
    // From Wear OS 6 the app stays resumed, dimmed, with the wrist down.
    DisposableEffect(Unit) {
        val screenOff = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = lookedAway()
        }
        context.registerReceiver(screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF))
        onDispose { context.unregisterReceiver(screenOff) }
    }
    // Longer for someone who has asked Android for more time to act.
    val undoMillis = LocalAccessibilityManager.current
        ?.calculateRecommendedTimeoutMillis(UNDO_MILLIS, containsText = true, containsControls = true) ?: UNDO_MILLIS

    Box(modifier = Modifier.fillMaxSize()) {
        when (val members = state.members) {
            UiState.Loading -> LoadingScreen()
            is UiState.Error -> state.unsent?.let { NotLogged(it, members.message, onRetry = vm::retry) }
                ?: ErrorScreen(members, onRetry = vm::retry, onSignOut = onSignOut)
            is UiState.Content -> PickerContent(
                state = state,
                onToggle = vm::toggle,
                onConfirm = { vm.submitSelection(undoMillis) },
                onDeselectAll = vm::deselectAll,
            )
        }

        // Swiping it away is an undo too: it leads back to the picker.
        Dialog(showDialog = state.canUndo, onDismissRequest = vm::undo) {
            // As confirmed: it's still on its way out when the outcome changes the state.
            val members = remember { state.selected }
            HiddenWhenDimmed { Countdown(members, undoMillis, onUndo = vm::undo) }
        }

        AnimatedVisibility(
            visible = state.confirmed,
            enter = fadeIn(),
            exit = fadeOut(),
        ) {
            ConfirmedOverlay(state.selected)
        }
    }
}

@Composable
private fun PickerContent(
    state: PickerState,
    onToggle: (String) -> Unit,
    onConfirm: () -> Unit,
    onDeselectAll: () -> Unit,
) {
    val groups = state.groups
    // Open on the first member, past the title, Deselect all and any heading.
    val listState = rememberScalingLazyListState(initialCenterItemIndex = if (groups.size > 1) 3 else 2)
    val anySelected = state.selectedUuids.isNotEmpty()

    Box(modifier = Modifier.fillMaxSize()) {
        ScalingLazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 8.dp),
            state = listState,
            anchorType = ScalingLazyListAnchorType.ItemCenter,
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            item {
                Text(
                    text = "Who's fronting?",
                    style = MaterialTheme.typography.title3,
                    color = MaterialTheme.colors.onBackground,
                    textAlign = TextAlign.Center,
                )
            }

            item {
                Chip(
                    onClick = onDeselectAll,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = anySelected && !state.submitting,
                    label = {
                        Text(
                            text = "Deselect all",
                            style = MaterialTheme.typography.button,
                        )
                    },
                    colors = ChipDefaults.secondaryChipColors(),
                )
            }

            for ((group, members) in groups) {
                // One heading alone says nothing.
                if (groups.size > 1) {
                    item(key = group) {
                        Text(
                            text = when (group) {
                                MemberGroup.Fronting -> "Fronting now"
                                MemberGroup.Recent -> "Recent"
                                MemberGroup.Others -> "Everyone else"
                            },
                            modifier = Modifier.semantics { heading() },
                            style = MaterialTheme.typography.caption1,
                            color = MaterialTheme.colors.primary,
                        )
                    }
                }
                items(members, key = { it.uuid }) { member ->
                    val position = state.selectedUuids.indexOf(member.uuid)
                    val isSelected = position >= 0
                    MemberChip(
                        member = member,
                        selected = isSelected,
                        // 1-based position so the user sets and sees the front order.
                        selectionNumber = if (isSelected) position + 1 else null,
                        onClick = { onToggle(member.uuid) },
                        modifier = Modifier.semantics {
                            role = Role.Checkbox
                            toggleableState = ToggleableState(isSelected)
                            stateDescription = if (isSelected) "Fronting, number ${position + 1}" else "Not fronting"
                        },
                    )
                }
            }
        }
        PositionIndicator(scalingLazyListState = listState)
        // With nobody picked it switches out; the countdown says so while it can still be undone.
        key(state.canUndo) {
            PinnedButton(if (state.submitting) "Saving…" else "Switch", onClick = onConfirm, enabled = !state.submitting, scrolls = listState)
        }
    }
}

private fun List<Member>.names() = joinToString { it.displayLabel }

/** Who a confirmed switch is to, until [millis] run out. */
@Composable
private fun Countdown(members: List<Member>, millis: Long, onUndo: () -> Unit) {
    val left = remember { Animatable(1f) }
    LaunchedEffect(Unit) {
        left.animateTo(0f, tween(millis.toInt(), easing = LinearEasing))
    }
    Box(modifier = Modifier.fillMaxSize().background(MaterialTheme.colors.background)) {
        SwitchedTo(if (members.isEmpty()) "Switching out" else "Switching to", members, Modifier.padding(bottom = PinnedButtonRoom))
        PinnedButton("Undo", onClick = onUndo, color = MaterialTheme.colors.surface, onColor = MaterialTheme.colors.onSurface)
        CircularProgressIndicator(
            progress = left.value,
            // Not read out: it would interrupt the names as it runs.
            modifier = Modifier.fillMaxSize().padding(2.dp).clearAndSetSemantics { },
            strokeWidth = 4.dp,
        )
    }
}

@Composable
private fun SwitchedTo(what: String, members: List<Member>, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(start = 24.dp, end = 24.dp, top = 24.dp)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Assertive },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(what, style = MaterialTheme.typography.body2, textAlign = TextAlign.Center)
        if (members.isNotEmpty()) {
            Text(
                members.names(),
                style = MaterialTheme.typography.title2,
                color = MaterialTheme.colors.primary,
                textAlign = TextAlign.Center,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** A switch that didn't get through, kept to be tried again. */
@Composable
private fun NotLogged(members: List<Member>, reason: String, onRetry: () -> Unit) = ErrorScreen(
    title = "Not logged yet",
    message = "$reason Your choice is kept: ${if (members.isEmpty()) "nobody fronting" else members.names()}.",
    onRetry = onRetry,
)

/**
 * Drawn over the picker, so it brings its own backdrop: without one, the amber
 * text landed on whatever was underneath, often the amber button,
 * and all but vanished. The backdrop also takes taps for the moment it's up, so
 * nothing underneath can be pressed again on the way out.
 */
@Composable
private fun ConfirmedOverlay(members: List<Member>) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colors.background.copy(alpha = 0.92f))
            .pointerInput(Unit) { detectTapGestures { } },
    ) {
        SwitchedTo(if (members.isEmpty()) "Switched out ✓" else "Switched to ✓", members, Modifier.padding(bottom = 24.dp))
    }
}
