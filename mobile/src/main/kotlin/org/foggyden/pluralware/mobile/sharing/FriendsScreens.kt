package org.foggyden.pluralware.mobile.sharing

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import java.time.Instant
import org.foggyden.pluralware.mobile.ui.LocalClock
import org.foggyden.pluralware.mobile.ui.components.ConfirmDialog
import org.foggyden.pluralware.mobile.ui.components.SettingsGroup
import org.foggyden.pluralware.mobile.ui.components.SettingsPage
import org.foggyden.pluralware.mobile.ui.components.SettingsRow
import org.foggyden.pluralware.mobile.ui.components.TextDialog
import org.foggyden.pluralware.mobile.ui.components.WideOutlinedButton
import org.foggyden.pluralware.shared.notify.Friend
import org.foggyden.pluralware.shared.notify.LastSent
import org.foggyden.pluralware.shared.notify.SendOutcome
import org.foggyden.pluralware.shared.ui.relativeTo

/** Everyone switches are shared with. [readOnly] without a PluralKit token. */
@Composable
internal fun FriendsContent(
    friends: List<Friend>,
    gone: Set<String>,
    failures: Map<String, String>,
    frontIsPrivate: Boolean,
    readOnly: Boolean,
    onBack: () -> Unit,
    onAdd: () -> Unit,
    onCode: () -> Unit,
    onOpen: (String) -> Unit,
) {
    SettingsPage("Friends", onBack = onBack) {
        if (readOnly) {
            Hint("Connect your system to change these.")
        } else {
            if (frontIsPrivate) PrivateFrontWarning()
            Button(onClick = onAdd, modifier = Modifier.fillMaxWidth()) { Text("Add a friend") }
            WideOutlinedButton("Enter a follow code", onClick = onCode)
        }
        if (friends.isEmpty()) {
            Hint("Nobody yet. Sharing is off until you add someone.")
        } else {
            SettingsGroup {
                friends.forEach { friend ->
                    SettingsRow(
                        friend.label,
                        second = friend.method,
                        error = friendProblem(friend, friend.id in gone, failures[friend.id]),
                        onClick = if (readOnly) null else ({ onOpen(friend.id) }),
                    )
                }
            }
        }
    }
}

internal data class FriendActions(
    val back: () -> Unit = {},
    val test: () -> Unit = {},
    /** Returns whether the code was one. */
    val newCode: (String) -> Boolean = { false },
    val history: (Boolean) -> Unit = {},
    val details: (Boolean) -> Unit = {},
    val links: (Boolean) -> Unit = {},
    val rename: (String) -> Unit = {},
    val remove: () -> Unit = {},
)

/** One friend: how sending to them goes, and what can be done about it. */
@Composable
internal fun FriendContent(
    friend: Friend,
    gone: Boolean,
    failure: String?,
    lastSent: LastSent?,
    relaySends: Boolean,
    testing: Boolean,
    testResult: SendOutcome?,
    codeError: String?,
    actions: FriendActions,
) {
    var renaming by rememberSaveable { mutableStateOf(false) }
    var removing by rememberSaveable { mutableStateOf(false) }
    SettingsPage(friend.label, onBack = actions.back) {
        val now = LocalClock.current.instant()
        Text(
            lastSent?.let {
                "Last sent from this phone: \"${it.text}\", " +
                    Instant.ofEpochMilli(it.atEpochMillis).relativeTo(now)
            } ?: "Nothing sent from this phone yet.",
        )
        friendProblem(friend, gone, failure)?.let { ErrorText(it) }
        Hint(
            if (relaySends) {
                "Your relay sends your switches, so what it sends isn't listed here."
            } else {
                "Only switches made in PluralWare are sent. Ones made in Discord aren't."
            },
        )

        Button(onClick = actions.test, enabled = !testing) { Text(if (testing) "Sending..." else "Send a test") }
        if (testResult != null) {
            val result = when (testResult) {
                SendOutcome.Delivered -> "Sent. Ask them if it arrived."
                // Why is said above, once it's marked.
                SendOutcome.Gone -> "It didn't arrive."
                is SendOutcome.Failed -> friendProblem(friend, false, testResult.reason)
            }
            Text(
                result + if (relaySends) " This went from your phone, not your relay." else "",
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }

        when (friend) {
            is Friend.Private -> {
                SettingsGroup {
                    SettingsRow(
                        "Can see history",
                        second = "Their PluralWare lists your past switches. Off, it keeps only the latest.",
                        modifier = Modifier.toggleable(value = friend.history, role = Role.Switch, onValueChange = actions.history),
                    ) {
                        Switch(checked = friend.history, onCheckedChange = null, modifier = Modifier.padding(start = 12.dp))
                    }
                }
                Hint(
                    "A change reaches them with your next switch or test. Turning it off then deletes the list they have, " +
                        "if their PluralWare is up to date. Nothing can stop them keeping a list of their own." +
                        if (relaySends) " Your relay has to be up to date too." else " So does the PluralWare on your watch, if you have one.",
                )
                SettingsGroup {
                    SettingsRow(
                        "Show pictures and pronouns",
                        second = "Sends each fronter's picture, pronouns and color with their name.",
                        modifier = Modifier.toggleable(value = friend.details, role = Role.Switch, onValueChange = actions.details),
                    ) {
                        Switch(checked = friend.details, onCheckedChange = null, modifier = Modifier.padding(start = 12.dp))
                    }
                    SettingsRow(
                        "Link to PluralKit",
                        second = "Adds links to your system and the members you share with them.",
                        modifier = Modifier.toggleable(value = friend.links, role = Role.Switch, onValueChange = actions.links),
                    ) {
                        Switch(checked = friend.links, onCheckedChange = null, modifier = Modifier.padding(start = 12.dp))
                    }
                }
                Hint(
                    "With a link, they can see everything you've left public in PluralKit. That can include your member list, " +
                        "who's fronting and your past switches, even members they're only told about as \"someone\". " +
                        "Turning it off can't take back a link they've had.",
                )
                Hint(
                    if (relaySends) {
                        "Your relay sends your switches without these. Only corrections, which your phone sends, have them."
                    } else {
                        "From your next switch on, for members you share, and only what's public in PluralKit. " +
                            "A picture kept anywhere but PluralKit's own server shows as an initial. " +
                            "The PluralWare on your watch has to be up to date too, if you have one."
                    },
                )
            }
            is Friend.Simple -> Hint("Past messages stay in their ntfy app, so they can look back at your switches.")
            is Friend.Discord -> Hint("Past messages stay in the channel, so anyone in it can look back at your switches.")
        }

        if (friend is Friend.Private) {
            var code by remember { mutableStateOf("") }
            FollowCodeField(code, { code = it }, "Enter a new follow code", codeError)
            OutlinedButton(onClick = { if (actions.newCode(code)) code = "" }, enabled = code.isNotBlank()) { Text("Save") }
        }

        WideOutlinedButton("Rename", onClick = { renaming = true })
        WideOutlinedButton("Remove", onClick = { removing = true })
    }

    if (renaming) {
        TextDialog(
            "Rename",
            initial = friend.label,
            canBeBlank = false,
            onSave = {
                renaming = false
                actions.rename(it)
            },
            onDismiss = { renaming = false },
        )
    }
    if (removing) {
        val back = when (friend) {
            is Friend.Private -> "a new follow code."
            is Friend.Simple -> "to send them a new topic."
            is Friend.Discord -> "the webhook link. To stop the link working, delete the webhook in Discord."
        }
        ConfirmDialog(
            title = "Remove ${friend.label}?",
            text = "They'll stop hearing about your switches. To add them back you'll need $back",
            confirm = "Remove",
            onConfirm = actions.remove,
            onDismiss = { removing = false },
        )
    }
}

/** A follow code a friend sent back. */
@Composable
internal fun FollowCodeContent(error: String?, onBack: () -> Unit, onAdd: (String, String) -> Unit) {
    var code by remember { mutableStateOf("") }
    var label by rememberSaveable { mutableStateOf("") }
    SettingsPage("Enter a follow code", onBack = onBack) {
        FollowCodeField(code, { code = it }, "Their follow code", error)
        OutlinedTextField(
            value = label,
            onValueChange = { label = it },
            label = { Text("Name (optional)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Button(onClick = { onAdd(code, label) }, enabled = code.isNotBlank()) { Text("Add friend") }
    }
}

@Composable
private fun FollowCodeField(value: String, onValueChange: (String) -> Unit, label: String, error: String?) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        isError = error != null,
        supportingText = error?.let { { Text(it) } },
        modifier = Modifier.fillMaxWidth(),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false),
    )
}
