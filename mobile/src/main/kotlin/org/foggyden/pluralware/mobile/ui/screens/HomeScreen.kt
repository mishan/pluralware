package org.foggyden.pluralware.mobile.ui.screens

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import org.foggyden.pluralware.mobile.R
import org.foggyden.pluralware.mobile.following.FollowNotifications
import org.foggyden.pluralware.mobile.following.FollowStatus
import org.foggyden.pluralware.mobile.following.FollowStep
import org.foggyden.pluralware.mobile.following.FollowingViewModel
import org.foggyden.pluralware.mobile.following.SmallFaces
import org.foggyden.pluralware.mobile.following.step
import org.foggyden.pluralware.mobile.ui.ConnectPrompt
import org.foggyden.pluralware.mobile.ui.LocalClock
import org.foggyden.pluralware.mobile.ui.components.MemberLine
import org.foggyden.pluralware.shared.model.Member
import org.foggyden.pluralware.shared.notify.Follow
import org.foggyden.pluralware.shared.repository.PluralKitRepository
import org.foggyden.pluralware.shared.settings.SettingsStore
import org.foggyden.pluralware.shared.ui.elapsedSince
import org.foggyden.pluralware.shared.ui.relativeTo
import org.foggyden.pluralware.shared.ui.state.FronterStreak
import org.foggyden.pluralware.shared.ui.state.FrontersState
import org.foggyden.pluralware.shared.ui.state.UiState
import org.foggyden.pluralware.shared.ui.viewmodel.FrontersViewModel

/** The person's own system, as Home's first card shows it. */
internal sealed interface YourSystem {
    data class Connected(val fronters: UiState<FrontersState>) : YourSystem

    /** [dismissed]: the offer to connect was put away, and is one row. */
    data class NotConnected(val dismissed: Boolean) : YourSystem
}

/** Where Home leads, and what its cards do. */
internal data class HomeActions(
    val switch: () -> Unit = {},
    val history: () -> Unit = {},
    val members: () -> Unit = {},
    val settings: () -> Unit = {},
    val refresh: () -> Unit = {},
    val retry: () -> Unit = {},
    val connect: () -> Unit = {},
    /** PluralKit rejected the token: sign out, then connect with a new one. */
    val reconnect: () -> Unit = {},
    val dismissConnect: (Boolean) -> Unit = {},
    val follow: () -> Unit = {},
    val openFollow: (Follow) -> Unit = {},
    val sendCode: (Follow) -> Unit = {},
    val retryFollow: (Follow) -> Unit = {},
    val turnOnNotifications: () -> Unit = {},
)

/** Home, with a PluralKit account ([repository]) or without: your system, then the systems you follow. */
@Composable
internal fun HomeScreen(
    repository: PluralKitRepository?,
    settingsStore: SettingsStore,
    connectPrompt: ConnectPrompt,
    following: FollowingViewModel,
    /** All but the ones Home's own ViewModels do. */
    actions: HomeActions,
) {
    val dismissed by connectPrompt.dismissed.collectAsState()
    val follows by following.follows.collectAsState()
    val context = LocalContext.current
    var notificationsOn by remember { mutableStateOf(true) }
    LifecycleResumeEffect(Unit) {
        notificationsOn = FollowNotifications.areOn(context)
        onPauseOrDispose {}
    }
    val fronters = repository?.let { fronters(it, settingsStore) }
    HomeContent(
        system = fronters?.let { YourSystem.Connected(it.state.collectAsState().value) } ?: YourSystem.NotConnected(dismissed),
        follows = follows,
        notificationsOn = notificationsOn,
        actions = actions.copy(
            refresh = { fronters?.refresh() },
            retry = { fronters?.load() },
            dismissConnect = connectPrompt::setDismissed,
            turnOnNotifications = {
                // Its settings page rather than Android's question, which it stops asking after two refusals.
                context.startActivity(
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
                )
            },
        ),
    )
}

/** The front's ViewModel, refreshing while Home shows. */
@Composable
private fun fronters(repository: PluralKitRepository, settingsStore: SettingsStore): FrontersViewModel {
    val vm: FrontersViewModel = viewModel(factory = FrontersViewModel.Factory(repository, settingsStore))
    val intervalSeconds by vm.refreshIntervalSeconds.collectAsState()
    val lifecycleOwner = LocalLifecycleOwner.current

    // As on the watch: refresh whenever the screen comes into view, then poll
    // on the configured interval while it stays there. repeatOnLifecycle
    // cancels the loop in the background, so nothing polls unseen.
    LaunchedEffect(lifecycleOwner, intervalSeconds) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            vm.poll()
            val seconds = intervalSeconds
            if (seconds > 0) {
                while (isActive) {
                    delay(seconds * 1000L)
                    vm.poll()
                }
            }
        }
    }
    return vm
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HomeContent(system: YourSystem, follows: List<Follow>, notificationsOn: Boolean, actions: HomeActions) {
    val connected = system as? YourSystem.Connected
    val front = (connected?.fronters as? UiState.Content)?.value
    val rejected = (connected?.fronters as? UiState.Error)?.unauthorized == true
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("PluralWare") },
                actions = {
                    IconButton(onClick = actions.settings) {
                        Icon(Icons.Filled.Settings, contentDescription = "Settings")
                    }
                },
            )
        },
        floatingActionButton = {
            when {
                connected == null -> HomeButton("Follow someone", rememberVectorPainter(Icons.Filled.Add), actions.follow)
                // PluralKit would refuse a switch too.
                !rejected -> HomeButton("Switch", painterResource(R.drawable.widget_switch), actions.switch)
            }
        },
    ) { padding ->
        val listState = rememberLazyListState()
        // After a new switch, here or anywhere else, start from the top; not on coming back to Home.
        var scrolledFor by rememberSaveable { mutableStateOf<String?>(null) }
        front?.let {
            // Empty with no switch yet: the first one is new too.
            val uuid = it.switch?.uuid.orEmpty()
            LaunchedEffect(uuid) {
                if (scrolledFor != null && scrolledFor != uuid) listState.animateScrollToItem(0)
                scrolledFor = uuid
            }
        }
        Refreshable(front?.refreshing, actions.refresh, Modifier.padding(padding)) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                // Room for the last card to scroll clear of the floating button.
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 88.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item(key = "system") {
                    when (system) {
                        is YourSystem.Connected -> FrontCard(system.fronters, actions)
                        is YourSystem.NotConnected -> ConnectCard(system.dismissed, actions)
                    }
                }
                if (follows.isNotEmpty() && !notificationsOn) {
                    item(key = "notifications") { NotificationsOffCard(actions.turnOnNotifications) }
                }
                item(key = "follows") {
                    Row(modifier = Modifier.padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "Systems you follow",
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.weight(1f).semantics { heading() },
                        )
                        if (connected != null) TextButton(onClick = actions.follow) { Text("Follow someone") }
                    }
                }
                if (follows.isEmpty()) {
                    item(key = "none") {
                        Text(
                            "Get a notification when a friend's system switches. You don't need a PluralKit account for that.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                items(follows, key = { it.instance }) { FollowCard(it, actions) }
            }
        }
    }
}

// Not the overload that takes an icon and a text: it hides the text from screen readers.
@Composable
private fun HomeButton(label: String, icon: Painter, onClick: () -> Unit) =
    ExtendedFloatingActionButton(onClick = onClick, containerColor = MaterialTheme.colorScheme.primary) {
        Icon(icon, contentDescription = null)
        Spacer(Modifier.width(12.dp))
        Text(label)
    }

/** Pull to refresh, once there's a front to refresh ([refreshing] is null without one). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Refreshable(refreshing: Boolean?, onRefresh: () -> Unit, modifier: Modifier, content: @Composable () -> Unit) {
    if (refreshing == null) {
        Box(modifier.fillMaxSize()) { content() }
    } else {
        PullToRefreshBox(isRefreshing = refreshing, onRefresh = onRefresh, modifier = modifier.fillMaxSize()) { content() }
    }
}

@Composable
private fun HomeCard(content: @Composable ColumnScope.() -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = CARD_SHAPE,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
}

/** Your system, connected. Its loading and errors stay in here, so the systems you follow always show. */
@Composable
private fun FrontCard(state: UiState<FrontersState>, actions: HomeActions) = HomeCard {
    when (state) {
        UiState.Loading -> {
            CardTitle("Your system")
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        is UiState.Error -> {
            CardTitle(if (state.unauthorized) "Signed out by PluralKit" else "Your system")
            Secondary(
                if (state.unauthorized) {
                    "PluralKit no longer accepts this token. Connect again with a new one; who you share switches with is kept."
                } else {
                    state.message
                },
            )
            if (state.unauthorized) {
                Button(onClick = actions.reconnect) { Text("Reconnect") }
            } else {
                Button(onClick = actions.retry) { Text("Retry") }
            }
        }
        is UiState.Content -> {
            Front(state.value)
            if (state.value.refreshFailed) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Couldn't refresh",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = actions.refresh, enabled = !state.value.refreshing) { Text("Retry") }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = actions.history, modifier = Modifier.weight(1f)) { Text("History") }
                OutlinedButton(onClick = actions.members, modifier = Modifier.weight(1f)) { Text("Members") }
            }
        }
    }
}

@Composable
private fun Front(state: FrontersState) {
    val switch = state.switch
    if (switch == null) {
        // A system that has never registered a switch (PluralKit's 204).
        CardTitle("No switches yet")
        Secondary("Log your first switch to see who's fronting here.")
        return
    }
    Column {
        CardTitle(if (switch.isSwitchOut) "Nobody's fronting" else "Fronting now")
        Secondary(
            (if (switch.isSwitchOut) "Switched out " else "Since ") + switch.timestamp.relativeTo(LocalClock.current.instant()),
        )
    }
    switch.members.forEach { Fronter(it, state.streaks[it.uuid]) }
}

/**
 * One fronter, with how long they've been fronting across switches: a
 * co-fronter who stayed through the last switch keeps their longer streak.
 * ">" marks a streak older than the history we fetched.
 */
@Composable
private fun Fronter(member: Member, streak: FronterStreak?) {
    val now = LocalClock.current.instant()
    val fronting = streak?.let { "fronting for " + (if (it.truncated) ">" else "") + it.since.elapsedSince(now) }
    MemberLine(
        member = member,
        secondary = listOfNotNull(member.pronouns?.takeIf { it.isNotBlank() }, fronting).joinToString(" · "),
        modifier = Modifier.padding(vertical = 4.dp),
    )
}

@Composable
private fun ConnectCard(dismissed: Boolean, actions: HomeActions) {
    if (dismissed) {
        OutlinedHomeCard(
            onClick = { actions.dismissConnect(false) },
            modifier = Modifier.semantics {
                role = Role.Button
                stateDescription = "Collapsed"
            },
        ) {
            Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Your system: not connected",
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.weight(1f),
                )
                Icon(Icons.Filled.KeyboardArrowDown, contentDescription = null)
            }
        }
        return
    }
    HomeCard {
        CardTitle("Your system")
        Secondary("Connect your PluralKit account to see who's fronting, log switches and share them with friends.")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = actions.connect) { Text("Connect") }
            TextButton(onClick = { actions.dismissConnect(true) }) { Text("Not now") }
        }
    }
}

@Composable
private fun NotificationsOffCard(onTurnOn: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = CARD_SHAPE,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
        ),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text("Notifications are off", style = MaterialTheme.typography.titleMedium)
            Text("You'll only see switches when you open PluralWare.", style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = onTurnOn, modifier = Modifier.align(Alignment.End)) {
                Text("Turn on", color = MaterialTheme.colorScheme.onErrorContainer)
            }
        }
    }
}

@Composable
private fun FollowCard(follow: Follow, actions: HomeActions) {
    OutlinedHomeCard(onClick = { actions.openFollow(follow) }, needsYou = follow.step == FollowStep.SendCode) {
        Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            follow.front?.takeIf { follow.step == FollowStep.Live && it.named.isNotEmpty() }?.let {
                SmallFaces(it, modifier = Modifier.padding(end = 12.dp))
            }
            Column {
                Secondary(follow.system)
                FollowStatus(follow, onSendCode = { actions.sendCode(follow) }, onRetry = { actions.retryFollow(follow) })
            }
        }
    }
}

/** Quieter than [HomeCard], unless it [needsYou]: for what isn't about your own system. */
@Composable
private fun OutlinedHomeCard(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    needsYou: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Card(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        shape = CARD_SHAPE,
        colors = CardDefaults.cardColors(if (needsYou) colors.surfaceContainerHigh else colors.surfaceContainerLow),
        border = if (needsYou) null else BorderStroke(1.dp, colors.outlineVariant),
        content = content,
    )
}

@Composable
private fun CardTitle(text: String) =
    Text(text, style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })

@Composable
private fun Secondary(text: String) =
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

private val CARD_SHAPE = RoundedCornerShape(16.dp)
