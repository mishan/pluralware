package org.foggyden.pluralware.mobile.following

import android.app.Activity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import org.foggyden.pluralware.mobile.ui.LocalClock
import org.foggyden.pluralware.mobile.ui.components.BackTopBar
import org.foggyden.pluralware.shared.notify.Follow
import org.foggyden.pluralware.shared.notify.FollowEvent

/** One followed system: where the follow stands, and what they've told us. [onGone] runs once it's no longer followed. */
@Composable
fun FollowedScreen(viewModel: FollowingViewModel, instance: String, onBack: () -> Unit, onGone: () -> Unit) {
    val follows by viewModel.follows.collectAsState()
    val history by remember(viewModel, instance) { viewModel.history(instance) }.collectAsState(emptyList())
    val activity = LocalContext.current as Activity
    val follow = follows.firstOrNull { it.instance == instance }
    if (follow == null) {
        LaunchedEffect(Unit) { onGone() }
        return
    }
    FollowedContent(
        follow = follow,
        history = history,
        onBack = onBack,
        onSendCode = { viewModel.sendCode(activity, follow) },
        onRetry = { viewModel.retry(activity, follow) },
        onUnfollow = { viewModel.unfollow(follow) },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FollowedContent(
    follow: Follow,
    history: List<FollowEvent>,
    onBack: () -> Unit,
    onSendCode: () -> Unit,
    onRetry: () -> Unit,
    onUnfollow: () -> Unit,
) {
    var confirmingUnfollow by rememberSaveable { mutableStateOf(false) }
    val clock = LocalClock.current
    val today = LocalDate.now(clock)
    val days = history.takeUnless { follow.noHistory }.orEmpty().groupBy { Instant.ofEpochMilli(it.receivedAt).atZone(clock.zone).toLocalDate() }
    Scaffold(topBar = { BackTopBar(follow.system, onBack = onBack) }) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                ) {
                    Column(modifier = Modifier.padding(16.dp)) { FollowStatus(follow, onSendCode, onRetry, rows = true) }
                }
                follow.front?.profile?.takeIf { follow.step == FollowStep.Live }?.let { ProfileLink(it, "View system in PluralKit") }
                FlowRow {
                    if (follow.step == FollowStep.Live) {
                        TextButton(onClick = onSendCode) { Text("Resend follow code") }
                    }
                    TextButton(onClick = { confirmingUnfollow = true }) { Text("Unfollow") }
                }
            }
            if (days.isEmpty()) {
                item {
                    Text(
                        if (follow.noHistory) {
                            "They've chosen to share only their latest switch."
                        } else {
                            "Their switches will be listed here as they arrive."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            days.forEach { (day, events) ->
                item {
                    Text(
                        when (day) {
                            today -> "Today"
                            today.minusDays(1) -> "Yesterday"
                            else -> DATE.format(day)
                        },
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 8.dp).semantics { heading() },
                    )
                }
                items(events) { event ->
                    Column(modifier = Modifier.padding(vertical = 4.dp)) {
                        Text(event.text, style = MaterialTheme.typography.bodyLarge)
                        event.switchedAtInstant?.atZone(clock.zone)?.let { at ->
                            Text(
                                // It can be from another day than it arrived on.
                                (if (at.toLocalDate() == day) TIME else DATE_TIME).format(at),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
    if (confirmingUnfollow) {
        AlertDialog(
            onDismissRequest = { confirmingUnfollow = false },
            title = { Text("Unfollow ${follow.system}?") },
            text = {
                Text(
                    "Their switches stop reaching you, and what they've told you so far is deleted. " +
                        "To follow them again you'll need an invite.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmingUnfollow = false
                    onUnfollow()
                }) { Text("Unfollow") }
            },
            dismissButton = { TextButton(onClick = { confirmingUnfollow = false }) { Text("Cancel") } },
        )
    }
}

private val DATE = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
private val TIME = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)
private val DATE_TIME = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
