package org.foggyden.pluralware.mobile.sharing

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import org.foggyden.pluralware.mobile.ui.components.SettingsGroup
import org.foggyden.pluralware.mobile.ui.components.SettingsRow
import org.foggyden.pluralware.shared.notify.Friend
import org.foggyden.pluralware.shared.notify.NO_CONNECTION

/** Why [friend] isn't getting switches, in plain words; null if nothing's known to be wrong. */
internal fun friendProblem(friend: Friend, gone: Boolean, reason: String?): String? {
    if (gone) {
        return if (friend is Friend.Discord) {
            "Discord deleted or reset this webhook. Make a new one and add the channel again."
        } else {
            "Stopped receiving. Ask them for a new follow code."
        }
    }
    if (reason == null) return null
    val (server, asObject) = when (friend) {
        is Friend.Private -> "Their push service" to "their push service"
        is Friend.Simple -> "The ntfy server" to "the ntfy server"
        is Friend.Discord -> "Discord" to "Discord"
    }
    if (reason.startsWith(NO_CONNECTION)) return "Couldn't reach $asObject."
    val status = HTTP_STATUS.find(reason)?.groupValues?.get(1)?.toInt()
    return when {
        status != null && (status == 429 || status in 500..599) ->
            "$server had a problem (HTTP $status). It'll be tried again with your next switch."
        friend is Friend.Simple && (status == 401 || status == 403) ->
            "The ntfy server refused (HTTP $status). Check its access token."
        else -> "The last send failed: $reason"
    }
}

private val HTTP_STATUS = Regex("""^HTTP (\d{3})""")

/** The Friends row's second line, and whether it's about a problem. */
internal fun friendsSummary(friends: List<Friend>, gone: Set<String>, failures: Map<String, String>): Pair<String, Boolean> {
    if (friends.isEmpty()) return "Nobody yet" to false
    val count = if (friends.size == 1) "1 friend" else "${friends.size} friends"
    val troubled = friends.filter { friendProblem(it, it.id in gone, failures[it.id]) != null }
    return when (troubled.size) {
        0 -> count to false
        1 -> "$count - ${troubled.single().label} isn't receiving" to true
        else -> "$count - ${troubled.size} aren't receiving" to true
    }
}

internal val Friend.method: String
    get() = when (this) {
        is Friend.Private -> "Private (encrypted)"
        is Friend.Simple -> "Simple (ntfy topic)"
        // Never the webhook's link: it's the channel's credential.
        is Friend.Discord -> "Discord webhook"
    }

@Composable
internal fun PrivateFrontWarning() {
    SettingsGroup {
        SettingsRow(
            "Your front is private in PluralKit",
            second = "Sharing tells the friends you add who is fronting, even though PluralKit keeps it private.",
        )
    }
}

@Composable
internal fun Hint(text: String) =
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
internal fun ErrorText(text: String) =
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)

internal fun shareText(context: Context, text: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

/** A masked field for secrets: no autocorrect or suggestions, so the keyboard never learns it. */
@Composable
internal fun SecretField(value: String, onValueChange: (String) -> Unit, label: String) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.None,
            autoCorrectEnabled = false,
            keyboardType = KeyboardType.Password,
        ),
        modifier = Modifier.fillMaxWidth(),
    )
}
