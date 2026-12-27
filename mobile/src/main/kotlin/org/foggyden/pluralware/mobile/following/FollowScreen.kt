package org.foggyden.pluralware.mobile.following

import android.Manifest
import android.app.Activity
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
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
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import org.foggyden.pluralware.mobile.ui.components.BackTopBar

/** Accepting an invite (docs/notifications-design.md §4.4). [onFollowed] gets the new follow's instance. */
@Composable
fun FollowScreen(viewModel: FollowingViewModel, onBack: () -> Unit, onFollowed: (String) -> Unit) {
    val error by viewModel.inviteError.collectAsState()
    val activity = LocalContext.current as Activity
    val focus = LocalFocusManager.current
    val askForNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(viewModel) { viewModel.clearInviteError() }
    FollowContent(
        error = error,
        onBack = onBack,
        onFollow = { invite, myName ->
            viewModel.follow(activity, invite, myName, onFollowed).also { followed ->
                if (followed && Build.VERSION.SDK_INT >= 33) {
                    // With the keyboard still up, the prompt leaves Android 16 giving every Back to the keyboard.
                    focus.clearFocus()
                    askForNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
        },
    )
}

/** [onFollow] says whether the invite was one. */
@Composable
internal fun FollowContent(error: String?, onBack: () -> Unit, onFollow: (invite: String, myName: String) -> Boolean) {
    // The button can still be tapped while the screen fades away: a second tap would follow twice.
    var followed by remember { mutableStateOf(false) }
    var invite by rememberSaveable { mutableStateOf("") }
    var myName by rememberSaveable { mutableStateOf("") }
    Scaffold(topBar = { BackTopBar("Follow someone", onBack = onBack) }) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                "Get a notification when a system you follow switches. Messages are end-to-end encrypted: " +
                    "only this phone can read them.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = invite,
                onValueChange = { invite = it },
                label = { Text("Paste their invite") },
                isError = error != null,
                supportingText = error?.let { { Text(it) } },
                modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false),
            )
            OutlinedTextField(
                value = myName,
                onValueChange = { myName = it },
                label = { Text("Your name, as they'll see it") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Button(
                enabled = invite.isNotBlank(),
                onClick = { if (!followed) followed = onFollow(invite, myName) },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Follow") }
        }
    }
}
