package org.foggyden.pluralware.wear.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material.CircularProgressIndicator
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.Text
import org.foggyden.pluralware.shared.ui.state.UiState

@Composable
fun LoadingScreen() {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(
            modifier = Modifier.size(28.dp),
            strokeWidth = 3.dp,
            indicatorColor = MaterialTheme.colors.primary,
            trackColor = MaterialTheme.colors.surface,
        )
    }
}

/** Shows [error] with the action that fits it: retry, or sign out for a rejected token. */
@Composable
fun ErrorScreen(
    error: UiState.Error,
    onRetry: () -> Unit,
    onSignOut: () -> Unit,
) {
    if (error.unauthorized) {
        ErrorScreen(title = "Token not accepted", message = error.message, onSignOut = onSignOut)
    } else {
        ErrorScreen(message = error.message, onRetry = onRetry)
    }
}

@Composable
fun ErrorScreen(
    message: String,
    title: String = "Something went wrong",
    onRetry: (() -> Unit)? = null,
    onSignOut: (() -> Unit)? = null,
) {
    CenteredMessage {
        Text(
            text = title,
            style = MaterialTheme.typography.title3,
            color = MaterialTheme.colors.error,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = message,
            style = MaterialTheme.typography.caption1,
            color = MaterialTheme.colors.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        if (onRetry != null) {
            Spacer(Modifier.height(12.dp))
            CompactPillButton(label = "Retry", onClick = onRetry)
        }
        if (onSignOut != null) {
            Spacer(Modifier.height(12.dp))
            CompactPillButton(label = "Sign out", onClick = onSignOut)
        }
    }
}

@Composable
fun EmptyScreen(
    title: String,
    body: String? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    CenteredMessage {
        Text(
            text = title,
            style = MaterialTheme.typography.title3,
            color = MaterialTheme.colors.onBackground,
            textAlign = TextAlign.Center,
        )
        if (body != null) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = body,
                style = MaterialTheme.typography.caption1,
                color = MaterialTheme.colors.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(12.dp))
            CompactPillButton(label = actionLabel, onClick = onAction)
        }
    }
}

/** Text and buttons in the middle of the screen, scrolling when large text makes them taller than it. */
@Composable
internal fun CenteredMessage(content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            // Clear of the round screen's top and bottom.
            .padding(horizontal = 16.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        content = content,
    )
}
