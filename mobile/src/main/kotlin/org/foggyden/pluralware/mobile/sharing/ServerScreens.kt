package org.foggyden.pluralware.mobile.sharing

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.foggyden.pluralware.mobile.ui.components.ConfirmDialog
import org.foggyden.pluralware.mobile.ui.components.SettingsPage
import org.foggyden.pluralware.shared.notify.NtfyServer
import org.foggyden.pluralware.shared.notify.RelaySettings

@Composable
internal fun NtfyContent(server: NtfyServer?, error: String?, onBack: () -> Unit, onSave: (String, String) -> Unit) {
    var url by rememberSaveable(server) { mutableStateOf(server?.baseUrl.orEmpty()) }
    var token by remember(server) { mutableStateOf(server?.accessToken.orEmpty()) }
    SettingsPage("ntfy server", onBack = onBack) {
        Hint(
            "For friends who only have the ntfy app. Messages are readable by whoever runs the ntfy server, " +
                "so use a server you run yourself.",
        )
        OutlinedTextField(
            value = url,
            onValueChange = { url = it },
            label = { Text("ntfy server, e.g. https://ntfy.example.org") },
            singleLine = true,
            isError = error != null,
            supportingText = error?.let { { Text(it) } },
            modifier = Modifier.fillMaxWidth(),
        )
        SecretField(value = token, onValueChange = { token = it }, label = "Access token (servers with accounts)")
        if (url != server?.baseUrl.orEmpty() || token != server?.accessToken.orEmpty()) {
            OutlinedButton(onClick = { onSave(url, token) }) { Text("Save server") }
        }
    }
}

internal data class RelayActions(
    val back: () -> Unit = {},
    val save: (String, String) -> Unit = { _, _ -> },
    val signingToken: (String) -> Unit = {},
    val enable: (Boolean) -> Unit = {},
    val retry: () -> Unit = {},
    val remove: () -> Unit = {},
    val removeAnyway: () -> Unit = {},
    val shareCommand: (String) -> Unit = {},
    val retryOrphans: () -> Unit = {},
    val forget: (RelaySettings) -> Unit = {},
)

/** The relay, and the old ones still holding settings. Without [connected], only the old ones. */
@Composable
internal fun RelayContent(
    connected: Boolean,
    relay: RelaySettings?,
    configured: Boolean,
    error: String?,
    removeFailed: Boolean,
    orphans: List<RelaySettings>,
    actions: RelayActions,
) {
    var forgetting by remember { mutableStateOf<RelaySettings?>(null) }
    forgetting?.let { orphan ->
        ConfirmDialog(
            title = "Forget this relay?",
            text = "${orphan.url} may still have your settings and keep sending. PluralWare will stop trying to delete them.",
            confirm = "Forget",
            onConfirm = { actions.forget(orphan) },
            onDismiss = { forgetting = null },
        )
    }
    SettingsPage("Relay", onBack = actions.back) {
        if (connected) RelayForm(relay, configured, error, removeFailed, actions)
        if (orphans.isNotEmpty()) {
            Text(
                "Relays still holding your settings",
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.semantics { heading() },
            )
            Hint(
                "These couldn't be reached when you let them go, so they may still have your friends' " +
                    "follow codes and keep sending. PluralWare retries each time you open Settings.",
            )
            orphans.forEach { orphan ->
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text(orphan.url, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    TextButton(
                        onClick = actions.retryOrphans,
                        modifier = Modifier.semantics { contentDescription = "Retry ${orphan.url}" },
                    ) { Text("Retry") }
                    TextButton(
                        onClick = { forgetting = orphan },
                        modifier = Modifier.semantics { contentDescription = "Forget ${orphan.url}" },
                    ) { Text("Forget") }
                }
            }
        }
    }
}

@Composable
private fun RelayForm(
    relay: RelaySettings?,
    configured: Boolean,
    error: String?,
    removeFailed: Boolean,
    actions: RelayActions,
) {
    var url by rememberSaveable(relay?.url) { mutableStateOf(relay?.url.orEmpty()) }
    var secret by remember(relay?.adminSecret) { mutableStateOf(relay?.adminSecret.orEmpty()) }
    var token by remember(relay?.signingToken) { mutableStateOf(relay?.signingToken.orEmpty()) }
    Hint(
        "Without one, friends hear about switches you make in PluralWare. A relay you host also " +
            "catches switches made in Discord or anywhere else. Setup is in the relay's README.",
    )
    Text(
        "PluralKit allows one webhook per system. If something else already uses it, such as a " +
            "Discord bot that announces your switches, this replaces it.",
        style = MaterialTheme.typography.bodyMedium,
        fontWeight = FontWeight.Medium,
    )
    OutlinedTextField(
        value = url,
        onValueChange = { url = it },
        label = { Text("Relay address, e.g. https://relay.example.org") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    SecretField(value = secret, onValueChange = { secret = it }, label = "Its admin secret")
    if (url.isNotBlank() && secret.isNotBlank() && (url != relay?.url || secret != relay.adminSecret)) {
        OutlinedButton(onClick = { actions.save(url, secret) }) { Text("Save relay") }
    }
    if (relay == null) return

    val command = "pk;s webhook ${relay.webhookUrl}"
    Hint("1. In a DM with PluralKit, run:")
    Text(command, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
    TextButton(onClick = { actions.shareCommand(command) }) { Text("Copy or share the command") }
    Hint("2. PluralKit shows a token and waits. Paste it here and save, then reply \"yes\" to PluralKit.")
    SecretField(value = token, onValueChange = { token = it }, label = "Token from PluralKit")
    if (token != relay.signingToken.orEmpty()) {
        OutlinedButton(onClick = { actions.signingToken(token) }) { Text("Save token") }
    }
    when {
        error != null -> {
            ErrorText(error)
            if (!removeFailed) TextButton(onClick = actions.retry) { Text("Retry") }
        }
        configured -> Hint("The relay has your settings.")
    }
    if (relay.signingToken != null) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .toggleable(value = relay.enabled, role = Role.Switch, onValueChange = actions.enable)
                .heightIn(min = 56.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Switch(checked = relay.enabled, onCheckedChange = null)
            Text("Send through the relay")
        }
        Hint(
            "3. Once PluralKit confirms the webhook, turn this on. The app stops sending while it's on, " +
                "so friends never get a switch twice.",
        )
    }
    if (removeFailed) {
        TextButton(onClick = actions.remove) { Text("Try removing again") }
        TextButton(onClick = actions.removeAnyway) { Text("Remove anyway (keep trying to delete from it)") }
    } else {
        var removing by rememberSaveable { mutableStateOf(false) }
        TextButton(onClick = { removing = true }) { Text("Remove relay") }
        if (removing) {
            ConfirmDialog(
                title = "Remove this relay?",
                text = "It's told to delete your settings and stops sending. To use it again you'll need to set up " +
                    "PluralKit's webhook again.",
                confirm = "Remove",
                onConfirm = actions.remove,
                onDismiss = { removing = false },
            )
        }
    }
}
