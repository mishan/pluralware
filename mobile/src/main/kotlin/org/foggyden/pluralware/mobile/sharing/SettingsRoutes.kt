package org.foggyden.pluralware.mobile.sharing

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import org.foggyden.pluralware.mobile.Routes
import org.foggyden.pluralware.mobile.leave
import org.foggyden.pluralware.mobile.ui.SettingsActions
import org.foggyden.pluralware.mobile.ui.SettingsContent
import org.foggyden.pluralware.mobile.ui.SettingsUi
import org.foggyden.pluralware.mobile.ui.SettingsViewModel
import org.foggyden.pluralware.mobile.ui.openLink

/**
 * Settings and the screens under it. [settingsFactory] is null without a
 * PluralKit token, which leaves Settings, a read-only Friends, and the old
 * relays.
 *
 * The screens share one [SharingViewModel], kept in [owner] rather than in any
 * one screen's entry: leaving a screen mustn't cancel an edit it's saving.
 */
fun NavGraphBuilder.settingsRoutes(
    nav: NavHostController,
    owner: ViewModelStoreOwner,
    sharingFactory: ViewModelProvider.Factory,
    settingsFactory: ViewModelProvider.Factory?,
) {
    val connected = settingsFactory != null

    @Composable
    fun sharing(): SharingViewModel = viewModel(viewModelStoreOwner = owner, factory = sharingFactory)

    composable(Routes.SETTINGS) { entry ->
        val vm = sharing()
        OnFirstOpen { vm.opened() }
        val context = LocalContext.current.applicationContext
        val state by vm.state.collectAsState()
        val config by vm.config.collectAsState()
        val gone by vm.gone.collectAsState()
        val failures by vm.failures.collectAsState()
        val orphans by vm.orphanedRelays.collectAsState()
        val shared = SettingsUi(
            connected = false,
            config = config,
            members = state.members,
            gone = gone,
            failures = failures,
            relayError = state.relayError,
            orphanedRelays = orphans.size,
            watchBehind = state.watchBehind,
        )
        val actions = SettingsActions(
            back = { nav.leave(entry) },
            connect = { entry.open(nav, Routes.CONNECT) },
            setTitle = vm::setTitle,
            named = { entry.open(nav, Routes.NAMED) },
            friends = { entry.open(nav, Routes.FRIENDS) },
            relay = { entry.open(nav, Routes.RELAY) },
            ntfy = { entry.open(nav, Routes.NTFY) },
            retryWatch = vm::retryWatch,
            openLink = { openLink(context, it) },
        )
        if (settingsFactory == null) {
            SettingsContent(shared, actions)
        } else {
            val settings: SettingsViewModel = viewModel(factory = settingsFactory)
            val system by settings.system.collectAsState()
            val preferences by settings.settings.collectAsState()
            val watch by settings.watch.collectAsState()
            val signingOut by settings.signingOut.collectAsState()
            SettingsContent(
                shared.copy(
                    connected = true,
                    system = system,
                    refreshInterval = preferences.refreshInterval,
                    hideNames = preferences.hideNames,
                    watch = watch,
                    signingOut = signingOut,
                ),
                actions.copy(
                    disconnect = settings::disconnect,
                    sendToWatch = settings::sendToWatch,
                    selectInterval = settings::setRefreshInterval,
                    hideNames = settings::setHideNames,
                ),
            )
        }
    }
    composable(Routes.FRIENDS) { entry ->
        val vm = sharing()
        val state by vm.state.collectAsState()
        val config by vm.config.collectAsState()
        val gone by vm.gone.collectAsState()
        val failures by vm.failures.collectAsState()
        FriendsContent(
            friends = config.friends,
            gone = gone,
            failures = failures,
            frontIsPrivate = state.system?.frontIsPrivate == true,
            readOnly = !connected,
            onBack = { nav.leave(entry) },
            onAdd = { entry.open(nav, Routes.ADD_FRIEND) },
            onCode = { entry.open(nav, Routes.FOLLOW_CODE) },
            onOpen = { entry.open(nav, Routes.friend(it)) },
        )
    }
    composable(Routes.RELAY) { entry ->
        val vm = sharing()
        val state by vm.state.collectAsState()
        val config by vm.config.collectAsState()
        val orphans by vm.orphanedRelays.collectAsState()
        val context = LocalContext.current.applicationContext
        RelayContent(
            connected = connected,
            relay = config.relay,
            configured = state.relayConfigured,
            error = state.relayError,
            removeFailed = state.relayRemoveFailed,
            orphans = orphans,
            actions = RelayActions(
                back = { nav.leave(entry) },
                save = vm::saveRelay,
                signingToken = vm::setSigningToken,
                enable = vm::setRelayEnabled,
                retry = vm::retryRelay,
                remove = vm::removeRelay,
                removeAnyway = vm::removeRelayAnyway,
                shareCommand = { shareText(context, it) },
                retryOrphans = vm::retryOrphans,
                forget = vm::forgetOrphan,
            ),
        )
    }
    if (!connected) return

    composable(Routes.NAMED) { entry ->
        val vm = sharing()
        val state by vm.state.collectAsState()
        val config by vm.config.collectAsState()
        NamedContent(
            loading = state.loading,
            loadError = state.loadError,
            members = state.members,
            shared = config.sharedMemberUuids,
            onBack = { nav.leave(entry) },
            onToggle = vm::toggleMember,
            onRetry = vm::load,
        )
    }
    composable(Routes.ADD_FRIEND) { entry ->
        val vm = sharing()
        OnFirstOpen { vm.forgetFormState() }
        val state by vm.state.collectAsState()
        val config by vm.config.collectAsState()
        val context = LocalContext.current.applicationContext
        LaunchedEffect(state.discordAdded) {
            // The ViewModel's own value: an earlier visit's may have just been forgotten.
            if (vm.state.value.discordAdded && nav.currentBackStackEntry == entry) {
                vm.forgetFormState()
                nav.popBackStack(Routes.FRIENDS, inclusive = false)
            }
        }
        AddFriendContent(
            frontIsPrivate = state.system?.frontIsPrivate == true,
            ntfy = config.ntfy,
            newTopicUrl = state.newTopicUrl,
            discordError = state.discordError,
            discordTesting = state.discordTesting,
            actions = AddFriendActions(
                back = { nav.leave(entry) },
                invite = vm::invite,
                shareInvite = { link ->
                    shareText(
                        context,
                        "Follow ${config.title}'s switches: open this link, or in PluralWare " +
                            "tap Follow someone and paste it.\n\n$link",
                    )
                },
                enterCode = { entry.open(nav, Routes.FOLLOW_CODE) },
                setUpNtfy = { entry.open(nav, Routes.NTFY) },
                addSimple = vm::addSimpleFriend,
                shareTopic = { shareText(context, it) },
                dismissTopic = vm::dismissNewTopic,
                addDiscord = vm::addDiscordChannel,
            ),
        )
    }
    composable(Routes.FOLLOW_CODE) { entry ->
        val vm = sharing()
        OnFirstOpen { vm.forgetFormState() }
        val state by vm.state.collectAsState()
        FollowCodeContent(
            error = state.followCodeError,
            onBack = { nav.leave(entry) },
            onAdd = { code, label ->
                // Not from a screen already on its way out: a second tap would add them twice.
                if (nav.currentBackStackEntry == entry && vm.addFollowCode(code, label)) {
                    nav.popBackStack(Routes.FRIENDS, inclusive = false)
                }
            },
        )
    }
    composable(Routes.FRIEND) { entry ->
        val vm = sharing()
        val id = entry.arguments?.getString("id").orEmpty()
        OnFirstOpen {
            vm.forgetFormState()
            vm.forgetTest(id)
        }
        val state by vm.state.collectAsState()
        val config by vm.config.collectAsState()
        val gone by vm.gone.collectAsState()
        val failures by vm.failures.collectAsState()
        val lastSent by vm.lastSent.collectAsState()
        val friend = config.friends.firstOrNull { it.id == id } ?: config.friends.firstOrNull { it.id == state.newIds[id] }
        if (friend == null) {
            // Removed, or given a new id along with a new follow code; not a test's, only on its way here.
            LaunchedEffect(Unit) {
                val now = vm.state.value.newIds[id]
                if (vm.config.value.friends.none { it.id == now }) nav.leave(entry)
            }
            return@composable
        }
        FriendContent(
            friend = friend,
            gone = friend.id in gone,
            failure = failures[friend.id],
            lastSent = lastSent[friend.id],
            relaySends = config.relaySends,
            testing = friend.id in state.testing,
            testResult = state.testResults[friend.id],
            codeError = state.followCodeError,
            actions = FriendActions(
                back = { nav.leave(entry) },
                test = { vm.sendTest(friend.id) },
                newCode = { vm.replaceFollowCode(friend.id, it) },
                history = { vm.setHistory(friend.id, it) },
                details = { vm.setDetails(friend.id, it) },
                links = { vm.setLinks(friend.id, it) },
                rename = { vm.rename(friend.id, it) },
                remove = { vm.removeFriend(friend.id) },
            ),
        )
    }
    composable(Routes.NTFY) { entry ->
        val vm = sharing()
        OnFirstOpen { vm.forgetFormState() }
        val state by vm.state.collectAsState()
        val config by vm.config.collectAsState()
        NtfyContent(config.ntfy, state.ntfyError, onBack = { nav.leave(entry) }, onSave = vm::setNtfyServer)
    }
}

/** Only while it's the screen showing: a quick second tap would open a second screen. */
private fun NavBackStackEntry.open(nav: NavHostController, route: String) {
    if (lifecycle.currentState == Lifecycle.State.RESUMED) nav.navigate(route)
}

/** Once for a visit to a screen: not on rotation, nor on coming back to it from a screen above. */
@Composable
private fun OnFirstOpen(block: () -> Unit) {
    var opened by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!opened) {
            opened = true
            block()
        }
    }
}
