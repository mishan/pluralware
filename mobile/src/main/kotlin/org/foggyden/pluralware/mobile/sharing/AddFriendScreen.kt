package org.foggyden.pluralware.mobile.sharing

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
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
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import org.foggyden.pluralware.mobile.ui.components.SettingsGroup
import org.foggyden.pluralware.mobile.ui.components.SettingsPage
import org.foggyden.pluralware.mobile.ui.components.SettingsRow
import org.foggyden.pluralware.shared.notify.NtfyServer

internal data class AddFriendActions(
    val back: () -> Unit = {},
    val invite: ((String) -> Unit) -> Unit = {},
    val shareInvite: (String) -> Unit = {},
    val enterCode: () -> Unit = {},
    val setUpNtfy: () -> Unit = {},
    val addSimple: (String) -> Unit = {},
    val shareTopic: (String) -> Unit = {},
    val dismissTopic: () -> Unit = {},
    val addDiscord: (String, String) -> Unit = { _, _ -> },
)

private enum class Method(val label: String, val who: String) {
    Private("PluralWare or a web browser", "Encrypted. Only their device can read it."),
    Ntfy("The ntfy app", "Whoever runs the ntfy server can read it."),
    Discord("A Discord channel", "Everyone in the channel can read it."),
}

/** Adding a friend: how they'll hear, then the form for that. */
@Composable
internal fun AddFriendContent(
    frontIsPrivate: Boolean,
    ntfy: NtfyServer?,
    newTopicUrl: String?,
    discordError: String?,
    discordTesting: Boolean,
    actions: AddFriendActions,
) {
    var method by rememberSaveable { mutableStateOf<Method?>(null) }
    SettingsPage("Add a friend", onBack = actions.back) {
        if (frontIsPrivate) PrivateFrontWarning()
        Text("How they'll hear", style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { heading() })
        SettingsGroup {
            Method.entries.forEach { option ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .selectable(selected = method == option, role = Role.RadioButton, onClick = { method = option })
                        .heightIn(min = 56.dp)
                        .padding(start = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = method == option, onClick = null)
                    Row { SettingsRow(option.label, second = option.who) }
                }
            }
        }
        when (method) {
            Method.Private -> PrivateForm(actions)
            Method.Ntfy -> NtfyForm(ntfy, newTopicUrl, actions)
            Method.Discord -> DiscordForm(discordError, discordTesting, actions.addDiscord)
            null -> Unit
        }
    }
}

@Composable
private fun PrivateForm(actions: AddFriendActions) {
    var inviteLink by rememberSaveable { mutableStateOf<String?>(null) }
    Hint("Invite them: they scan the code or open the link, in a browser or in PluralWare.")
    val link = inviteLink
    if (link == null) {
        Button(onClick = { actions.invite { inviteLink = it } }) { Text("Invite a friend") }
    } else {
        QrCode(text = link, modifier = Modifier.fillMaxWidth(0.7f))
        Hint("Have them scan this with their phone's camera.")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { actions.shareInvite(link) }) { Text("Share link") }
            TextButton(onClick = { inviteLink = null }) { Text("Done") }
        }
    }
    Hint("When they send back a follow code, enter it under Friends.")
    OutlinedButton(onClick = actions.enterCode) { Text("Enter a follow code") }
}

@Composable
private fun NtfyForm(ntfy: NtfyServer?, newTopicUrl: String?, actions: AddFriendActions) {
    var label by rememberSaveable { mutableStateOf("") }
    Hint(
        "For friends who only have the ntfy app. Messages are readable by whoever runs the ntfy server, " +
            "so use a server you run yourself.",
    )
    if (ntfy == null) {
        Text("This needs an ntfy server.")
        OutlinedButton(onClick = actions.setUpNtfy) { Text("Set up an ntfy server") }
        return
    }
    OutlinedTextField(
        value = label,
        onValueChange = { label = it },
        label = { Text("Friend's name") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedButton(onClick = { actions.addSimple(label); label = "" }) { Text("Add friend") }
    if (newTopicUrl != null) {
        Hint("Send them this topic to subscribe to in the ntfy app:")
        Text(newTopicUrl, fontFamily = FontFamily.Monospace)
        if (ntfy.accessToken != null) {
            Text(
                "On your server, give them read access:\nntfy access <their user> ${newTopicUrl.substringAfterLast('/')} read-only",
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { actions.shareTopic(newTopicUrl) }) { Text("Share") }
            TextButton(onClick = actions.dismissTopic) { Text("Done") }
        }
    }
}

@Composable
private fun DiscordForm(error: String?, testing: Boolean, onAdd: (String, String) -> Unit) {
    var url by remember { mutableStateOf("") }
    var label by rememberSaveable { mutableStateOf("") }
    Hint(
        "Posts each switch to a channel, through a webhook its server made (channel settings, Integrations, " +
            "Webhooks). Discord and everyone in the channel can read the posts, and they stay. Removing " +
            "the channel here stops the posts; to stop the link working, delete the webhook in Discord.",
    )
    OutlinedTextField(
        value = label,
        onValueChange = { label = it },
        label = { Text("Name, e.g. the server's") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    SecretField(value = url, onValueChange = { url = it }, label = "Webhook link")
    if (error != null) ErrorText(error)
    OutlinedButton(onClick = { onAdd(url, label) }, enabled = url.isNotBlank() && !testing) {
        Text(if (testing) "Posting a test message…" else "Post a test message and add")
    }
}
