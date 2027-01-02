package org.foggyden.pluralware.mobile.following

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.time.Instant
import org.foggyden.pluralware.mobile.ui.LocalClock
import org.foggyden.pluralware.shared.notify.Follow
import org.foggyden.pluralware.shared.ui.relativeTo

/** Where a follow stands: what's left to do, or that it's working ([Live]). */
internal enum class FollowStep { Stopped, Failed, Registering, CodeChanged, SendCode, Live }

internal val Follow.step: FollowStep
    get() = when {
        stopped -> FollowStep.Stopped
        problem != null -> FollowStep.Failed
        followCode == null -> FollowStep.Registering
        codeChanged -> FollowStep.CodeChanged
        lastText == null && !reached -> FollowStep.SendCode
        else -> FollowStep.Live
    }

/** What a followed system last said, or the step that's in the way, with its button. [rows]: each fronter on a row, not in words. */
@Composable
internal fun FollowStatus(follow: Follow, onSendCode: () -> Unit, onRetry: () -> Unit, rows: Boolean = false) {
    val step = follow.step
    val headline = when (step) {
        FollowStep.Stopped -> "Stopped receiving"
        FollowStep.Failed -> "Couldn't set up notifications"
        FollowStep.Registering -> "Setting up"
        FollowStep.CodeChanged -> "Your follow code changed"
        FollowStep.SendCode -> "One step left: send your follow code"
        FollowStep.Live -> follow.lastText ?: "Connected. Waiting for their first switch."
    }
    val detail = when (step) {
        FollowStep.Stopped -> "Your push app dropped this system, so their switches don't reach you. Follow again, then send them the new code."
        FollowStep.Failed -> follow.problem
        FollowStep.Registering -> "Registering with your push app…"
        FollowStep.CodeChanged -> "Until they have the new one, their switches won't reach you."
        FollowStep.SendCode ->
            "They can't reach you until they have it. Send it only to them: anyone with it can send you notifications."
        FollowStep.Live -> null
    }
    val broken = step == FollowStep.Stopped || step == FollowStep.Failed || step == FollowStep.CodeChanged
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val front = follow.front?.takeIf { rows && step == FollowStep.Live && it.named.isNotEmpty() }
        if (front != null) FrontRows(front) else Text(headline, style = MaterialTheme.typography.titleMedium)
        follow.lastSwitchedAt?.let { runCatching { Instant.parse(it) }.getOrNull() }?.let {
            Text(
                "Last update " + it.relativeTo(LocalClock.current.instant()),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        detail?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodyMedium,
                color = if (broken) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        when (step) {
            FollowStep.Stopped -> FilledTonalButton(onClick = onRetry) { Text("Follow again") }
            // Registering too: the push app may never answer.
            FollowStep.Failed, FollowStep.Registering -> FilledTonalButton(onClick = onRetry) { Text("Try again") }
            FollowStep.CodeChanged -> FilledTonalButton(onClick = onSendCode) { Text("Send new follow code") }
            FollowStep.SendCode -> Button(onClick = onSendCode, modifier = Modifier.fillMaxWidth()) { Text("Send follow code") }
            FollowStep.Live -> {}
        }
    }
}
