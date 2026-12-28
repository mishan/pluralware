package org.foggyden.pluralware.mobile.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import java.net.URI
import org.foggyden.pluralware.mobile.BuildConfig
import org.foggyden.pluralware.mobile.sharing.friendsSummary
import org.foggyden.pluralware.mobile.ui.components.SettingsGroup
import org.foggyden.pluralware.mobile.ui.components.SettingsPage
import org.foggyden.pluralware.mobile.ui.components.SettingsRow
import org.foggyden.pluralware.mobile.ui.components.TextDialog
import org.foggyden.pluralware.mobile.watch.WatchState
import org.foggyden.pluralware.shared.model.Member
import org.foggyden.pluralware.shared.model.SystemInfo
import org.foggyden.pluralware.shared.notify.SharingConfig
import org.foggyden.pluralware.shared.settings.RefreshInterval

/** What Settings shows. Without [connected], only what needs no PluralKit token. */
internal data class SettingsUi(
    val connected: Boolean = true,
    val system: SystemInfo? = null,
    val refreshInterval: RefreshInterval = RefreshInterval.MIN_1,
    val watch: WatchState = WatchState.Unsupported,
    val hideNames: Boolean = false,
    val signingOut: Boolean = false,
    val config: SharingConfig = SharingConfig(),
    /** Empty until they've loaded. */
    val members: List<Member> = emptyList(),
    val gone: Set<String> = emptySet(),
    val failures: Map<String, String> = emptyMap(),
    val relayError: String? = null,
    val orphanedRelays: Int = 0,
    val watchBehind: Boolean = false,
)

internal data class SettingsActions(
    val back: () -> Unit = {},
    val connect: () -> Unit = {},
    val disconnect: () -> Unit = {},
    val sendToWatch: () -> Unit = {},
    val hideNames: (Boolean) -> Unit = {},
    val selectInterval: (RefreshInterval) -> Unit = {},
    val setTitle: (String) -> Unit = {},
    val named: () -> Unit = {},
    val friends: () -> Unit = {},
    val relay: () -> Unit = {},
    val ntfy: () -> Unit = {},
    val retryWatch: () -> Unit = {},
    val openLink: (String) -> Unit = {},
)

@Composable
internal fun SettingsContent(ui: SettingsUi, actions: SettingsActions) {
    SettingsPage("Settings", onBack = actions.back) {
        SettingsGroup("Your system") {
            if (ui.connected) ConnectedRows(ui, actions) else SettingsRow("Connect", onClick = actions.connect)
        }
        // Without a token there's nothing to send a watch.
        if (ui.connected) WatchGroup(ui.watch, ui.hideNames, actions)
        SharingGroup(ui, actions)
        SettingsGroup("About") {
            SettingsRow("PluralWare ${BuildConfig.VERSION_NAME}")
            SettingsRow("Privacy policy", onClick = { actions.openLink("$SOURCE/blob/main/PRIVACY.md") })
            SettingsRow("Source code", onClick = { actions.openLink(SOURCE) })
        }
    }
}

/** Opens [url] in a browser, if the phone has one. */
internal fun openLink(context: Context, url: String) {
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

@Composable
private fun ConnectedRows(ui: SettingsUi, actions: SettingsActions) {
    var confirmingDisconnect by rememberSaveable { mutableStateOf(false) }
    var choosingInterval by rememberSaveable { mutableStateOf(false) }
    SettingsRow(
        ui.system?.let { "Connected as ${it.displayLabel()}" } ?: "Connected to PluralKit",
        second = "To use a different PluralKit token, disconnect first.",
    ) {
        TextButton(onClick = { confirmingDisconnect = true }, enabled = !ui.signingOut) {
            if (ui.signingOut) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                Spacer(Modifier.size(8.dp))
                Text("Disconnecting…")
            } else {
                Text("Disconnect")
            }
        }
    }
    SettingsRow("Refresh while open", second = ui.refreshInterval.label(), onClick = { choosingInterval = true })

    if (confirmingDisconnect) {
        AlertDialog(
            onDismissRequest = { confirmingDisconnect = false },
            title = { Text("Disconnect?") },
            text = {
                Text(
                    "PluralWare forgets your token on this phone and any watch, along with who you share " +
                        "switches with. Your PluralKit account isn't changed.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmingDisconnect = false
                    actions.disconnect()
                }) { Text("Disconnect") }
            },
            dismissButton = {
                TextButton(onClick = { confirmingDisconnect = false }) { Text("Cancel") }
            },
        )
    }
    if (choosingInterval) {
        AlertDialog(
            onDismissRequest = { choosingInterval = false },
            title = { Text("Refresh while open") },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        "How often PluralWare checks PluralKit for fronter changes while it's open, " +
                            "here and on a watch. It always checks when you open it.",
                    )
                    RefreshInterval.entries.forEach { interval ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .selectable(
                                    selected = interval == ui.refreshInterval,
                                    role = Role.RadioButton,
                                    onClick = {
                                        choosingInterval = false
                                        actions.selectInterval(interval)
                                    },
                                )
                                .heightIn(min = 48.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = interval == ui.refreshInterval, onClick = null)
                            Text(interval.label(), modifier = Modifier.padding(start = 12.dp))
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { choosingInterval = false }) { Text("Cancel") } },
        )
    }
}

/**
 * The watch, when this phone could have one. A phone without Wear OS shows
 * nothing here: the app is complete without a watch.
 */
@Composable
private fun WatchGroup(watch: WatchState, hideNames: Boolean, actions: SettingsActions) {
    val (message, action) = when (watch) {
        WatchState.Checking, WatchState.Unsupported -> return
        is WatchState.NotConnected -> if (watch.queued) {
            "No watch is connected right now. A paired watch gets your token when it reconnects." to "Send again"
        } else {
            "No watch is connected. Everything works on this phone; if you pair a Wear OS watch, " +
                "send it your token here." to "Send to watch"
        }
        is WatchState.Connected -> "${watch.watchName} is connected." to "Send to watch"
        WatchState.Sending -> "Sending to your watch…" to null
        is WatchState.Sent -> "Sent to ${watch.watchName}." to "Resend"
        is WatchState.Failed -> watch.message to "Try again"
    }
    val failed = watch is WatchState.Failed
    SettingsGroup("Watch") {
        SettingsRow(if (failed) "Sending didn't work" else message, error = message.takeIf { failed }) {
            if (action != null) TextButton(onClick = actions.sendToWatch) { Text(action) }
        }
        SettingsRow(
            "Hide names",
            second = "The watch face and tile say how many are fronting, not who. The watch app still shows names.",
            modifier = Modifier.toggleable(value = hideNames, role = Role.Switch, onValueChange = actions.hideNames),
        ) {
            Switch(checked = hideNames, onCheckedChange = null, modifier = Modifier.padding(start = 12.dp))
        }
    }
}

@Composable
private fun SharingGroup(ui: SettingsUi, actions: SettingsActions) {
    var editingTitle by rememberSaveable { mutableStateOf(false) }
    val config = ui.config
    SettingsGroup("Sharing your switches") {
        if (ui.connected) {
            SettingsRow("Notification title", second = config.title, onClick = { editingTitle = true })
            SettingsRow("Who may be named", second = named(config, ui.members), onClick = actions.named)
        } else {
            SettingsRow("Connect your system to share your switches.")
        }
        if (ui.connected || config.friends.isNotEmpty()) {
            val (summary, problem) = friendsSummary(config.friends, ui.gone, ui.failures)
            SettingsRow("Friends", second = summary.takeIf { !problem }, error = summary.takeIf { problem }, onClick = actions.friends)
        }
        val orphans = when (ui.orphanedRelays) {
            0 -> null
            1 -> "1 old relay still has your settings"
            else -> "${ui.orphanedRelays} old relays still have your settings"
        }
        if (ui.connected || orphans != null) {
            val state = when {
                config.relay == null -> "Not set up"
                config.relaySends -> "On"
                else -> "Off"
            }
            SettingsRow(
                "Relay",
                second = orphans ?: state.takeIf { ui.relayError == null },
                error = ui.relayError.takeIf { ui.connected },
                onClick = actions.relay,
            )
        }
        if (ui.connected) {
            SettingsRow(
                "ntfy server",
                second = config.ntfy?.baseUrl?.let { url -> runCatching { URI(url).host }.getOrNull() ?: url } ?: "Not set up",
                onClick = actions.ntfy,
            )
            val couldHaveWatch = ui.watch != WatchState.Checking && ui.watch != WatchState.Unsupported
            if (ui.watchBehind && couldHaveWatch) {
                SettingsRow("Your watch doesn't have your latest sharing settings") {
                    TextButton(onClick = actions.retryWatch) { Text("Try again") }
                }
            }
        }
    }

    if (editingTitle) {
        TextDialog(
            "Notification title",
            initial = config.title,
            explanation = TITLE_EXPLANATION,
            onSave = {
                editingTitle = false
                actions.setTitle(it)
            },
            onDismiss = { editingTitle = false },
        )
    }
}

private fun named(config: SharingConfig, members: List<Member>): String {
    fun count(n: Int) = if (n == 1) "1 member" else "$n members"
    if (members.isEmpty()) return count(config.sharedMemberUuids.size)
    return "${members.count { it.uuid in config.sharedMemberUuids }} of ${count(members.size)}"
}

private fun RefreshInterval.label(): String = when (this) {
    RefreshInterval.OFF -> "Off"
    RefreshInterval.SEC_30 -> "Every 30 seconds"
    RefreshInterval.MIN_1 -> "Every minute"
    RefreshInterval.MIN_5 -> "Every 5 minutes"
}

private fun SystemInfo.displayLabel(): String =
    name?.takeIf { it.isNotBlank() }
        ?: tag?.takeIf { it.isNotBlank() }
        ?: id

internal const val TITLE_EXPLANATION =
    "What friends see above the text. Your system name identifies you to anyone who sees their screen."

private const val SOURCE = "https://github.com/mishan/pluralware"
