package org.foggyden.pluralware.mobile

import android.app.Activity
import android.os.Bundle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import org.foggyden.pluralware.mobile.following.FollowScreen
import org.foggyden.pluralware.mobile.following.FollowedScreen
import org.foggyden.pluralware.mobile.following.FollowingViewModel
import org.foggyden.pluralware.mobile.sharing.SharingViewModel
import org.foggyden.pluralware.mobile.sharing.settingsRoutes
import org.foggyden.pluralware.mobile.ui.ConnectScreen
import org.foggyden.pluralware.mobile.ui.ConnectViewModel
import org.foggyden.pluralware.mobile.ui.SettingsViewModel
import org.foggyden.pluralware.mobile.ui.members.MemberEditorScreen
import org.foggyden.pluralware.mobile.ui.members.MembersScreen
import org.foggyden.pluralware.mobile.ui.screens.HistoryScreen
import org.foggyden.pluralware.mobile.ui.screens.HomeActions
import org.foggyden.pluralware.mobile.ui.screens.HomeScreen
import org.foggyden.pluralware.mobile.ui.screens.PickerScreen
import org.foggyden.pluralware.mobile.widget.PhoneWidgetSurfaces
import org.foggyden.pluralware.shared.handoff.MemberSync
import org.foggyden.pluralware.shared.handoff.SwitchSync
import org.foggyden.pluralware.shared.model.Switch
import org.foggyden.pluralware.shared.session.Session
import org.foggyden.pluralware.shared.session.SessionHolder
import org.foggyden.pluralware.shared.ui.viewmodel.PickerViewModel

object Routes {
    const val CONNECT = "connect"
    const val HOME = "home"
    const val PICK = "pick"
    const val HISTORY = "history"
    const val FIX_MEMBERS = "history/{switch}?members={members}"

    fun fixMembers(switch: Switch) = "history/${switch.uuid}?members=" + switch.members.joinToString(",") { it.uuid }

    /** What [fixMembers] put in the route. */
    fun fixing(arguments: Bundle?) = PickerViewModel.Editing(
        switchUuid = arguments?.getString("switch").orEmpty(),
        memberUuids = arguments?.getString("members").orEmpty().split(",").filter { it.isNotEmpty() },
    )
    const val MEMBERS = "members"
    const val EDIT_MEMBER = "members/{uuid}"

    fun editMember(uuid: String) = "members/$uuid"
    const val SETTINGS = "settings"
    const val NAMED = "settings/named"
    const val FRIENDS = "settings/friends"
    const val ADD_FRIEND = "settings/friends/add"
    const val FOLLOW_CODE = "settings/friends/code"
    const val FRIEND = "settings/friends/{id}"
    const val NTFY = "settings/ntfy"
    const val RELAY = "settings/relay"

    fun friend(id: String) = "settings/friends/$id"

    const val FOLLOW = "follow"
    const val FOLLOWED = "followed/{instance}"

    fun followed(instance: String) = FOLLOWED_PREFIX + instance

    /** The follow a [followed] route is for; null if it's another route. */
    fun followedInstance(route: String): String? =
        if (route.startsWith(FOLLOWED_PREFIX)) route.removePrefix(FOLLOWED_PREFIX) else null

    private const val FOLLOWED_PREFIX = "followed/"
}

/**
 * One home for everyone: your system, and the systems you follow. A PluralKit
 * token adds the screens that need one: the watch's three, members, and most
 * of settings (docs/phone-ui-design.md).
 *
 * As on the watch, everything signed in hangs off a [Session] keyed on the
 * token: its repository, and the store the screens' ViewModels live in. A new
 * token or a sign-out starts from scratch, so no screen keeps talking to
 * PluralKit with a token that's gone.
 *
 * [requestedRoute] is a screen asked for from outside, such as a followed
 * system from its notification; [onRequestHandled] runs once it's open.
 */
@Composable
fun PhoneApp(graph: AppGraph, requestedRoute: String?, onRequestHandled: () -> Unit) {
    val token by graph.tokenStore.tokenFlow.collectAsState()
    val sessions: SessionHolder = viewModel()
    val signedOut: SignedOutStore = viewModel()
    val current = token
    // Signing out swaps every screen, so what's to come after it is kept out here.
    var reconnecting by rememberSaveable { mutableStateOf(false) }
    key(current?.raw) {
        val owner: ViewModelStoreOwner
        val session: Session?
        if (current == null) {
            SideEffect { sessions.end() }
            owner = signedOut
            session = null
        } else {
            SideEffect { signedOut.reset() }
            session = sessions.sessionFor(current) { graph.newRepository(current) }
            owner = session
        }
        if (session != null) {
            // Every switch the app sees, and every member edit, reaches the widgets.
            val widgetContext = LocalContext.current.applicationContext
            LaunchedEffect(session) {
                val widgets = PhoneWidgetSurfaces.get(widgetContext)
                launch {
                    session.repository.loadedFronters.filterNotNull().collect { widgets.publish(it.switch, session.token) }
                }
                session.repository.memberEdits.drop(1).collect {
                    widgets.onMemberEdit(MemberSync.noticeOf(session.token, System.currentTimeMillis()))
                }
            }
            // While the app is showing, keep a watch on the same switch, both ways,
            // and tell it when a member is edited here.
            val lifecycleOwner = LocalLifecycleOwner.current
            val appContext = LocalContext.current.applicationContext
            LaunchedEffect(session, lifecycleOwner) {
                lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    launch {
                        SwitchSync.keepInSync(session.repository, session.token, push = { switch ->
                            graph.watchLink.shareSwitch(switch, session.token)
                        })
                    }
                    MemberSync.keepInSync(session.repository, session.token, push = {
                        MemberSync.push(appContext, session.token)
                    }, progress = session.memberSync)
                }
            }
        }
        CompositionLocalProvider(LocalViewModelStoreOwner provides owner) {
            val nav = rememberNavController()
            val context = LocalContext.current.applicationContext
            val following: FollowingViewModel = viewModel(factory = FollowingViewModel.Factory(graph.followingStore, context))
            NavHost(navController = nav, startDestination = Routes.HOME) {
                homeRoutes(graph, session, following, nav, onReconnect = {
                    reconnecting = true
                    graph.account.signOutRejected()
                })
                if (session != null) sessionRoutes(graph, session, nav)
                settingsRoutes(
                    nav = nav,
                    owner = owner,
                    sharingFactory = SharingViewModel.Factory(
                        graph.tokenStore, graph.sharingStore, context, graph.relayWrites, graph.announcer, graph.memberChanges,
                    ),
                    settingsFactory = session?.let { SettingsViewModel.Factory(it.repository, graph) },
                )
            }
            LaunchedEffect(requestedRoute) {
                val route = requestedRoute ?: return@LaunchedEffect
                val instance = Routes.followedInstance(route)
                // Not there to open: no longer followed, or the picker with no token. Home says what can be done.
                val there = if (instance != null) following.follows.value.any { it.instance == instance } else session != null
                if (there) nav.navigate(route) { launchSingleTop = true } else nav.popBackStack(Routes.HOME, inclusive = false)
                onRequestHandled()
            }
            if (session == null) {
                LaunchedEffect(Unit) {
                    if (reconnecting) nav.navigate(Routes.CONNECT)
                    reconnecting = false
                }
            }
        }
    }
}

/** Back from [entry], if it's still the screen showing: a second tap as it fades away would close Home too. */
internal fun NavHostController.leave(entry: NavBackStackEntry) {
    if (currentBackStackEntry == entry) popBackStack()
}

private fun NavGraphBuilder.homeRoutes(
    graph: AppGraph,
    session: Session?,
    following: FollowingViewModel,
    nav: NavHostController,
    onReconnect: () -> Unit,
) {
    composable(Routes.HOME) { entry ->
        // Only while it's the screen showing: a quick second tap would open a second screen.
        fun open(route: String): Unit = if (entry.lifecycle.currentState == Lifecycle.State.RESUMED) nav.navigate(route) else Unit
        val activity = LocalContext.current as Activity
        HomeScreen(
            repository = session?.repository,
            settingsStore = graph.settingsStore,
            connectPrompt = graph.connectPrompt,
            following = following,
            actions = HomeActions(
                switch = { open(Routes.PICK) },
                history = { open(Routes.HISTORY) },
                members = { open(Routes.MEMBERS) },
                settings = { open(Routes.SETTINGS) },
                connect = { open(Routes.CONNECT) },
                reconnect = onReconnect,
                follow = { open(Routes.FOLLOW) },
                openFollow = { open(Routes.followed(it.instance)) },
                sendCode = { following.sendCode(activity, it) },
                retryFollow = { following.retry(activity, it) },
            ),
        )
    }
    if (session == null) {
        composable(Routes.CONNECT) { entry ->
            ConnectScreen(
                viewModel = viewModel(factory = ConnectViewModel.Factory(graph)),
                onBack = { nav.leave(entry) },
            )
        }
    }
    composable(Routes.FOLLOW) { entry ->
        FollowScreen(
            viewModel = following,
            onBack = { nav.leave(entry) },
            onFollowed = { instance ->
                if (nav.currentBackStackEntry == entry) {
                    nav.navigate(Routes.followed(instance)) { popUpTo(Routes.HOME) }
                }
            },
        )
    }
    composable(Routes.FOLLOWED) { entry ->
        val instance = entry.arguments?.getString("instance").orEmpty()
        // Another system's notification reuses this entry.
        key(instance) {
            FollowedScreen(following, instance, onBack = { nav.leave(entry) }, onGone = { nav.leave(entry) })
        }
    }
}

private fun NavGraphBuilder.sessionRoutes(graph: AppGraph, session: Session, nav: NavHostController) {
    val repository = session.repository
    // Offered when PluralKit rejects the token; keeps sharing for reconnecting.
    val signOut = graph.account::signOutRejected
    composable(Routes.PICK) { entry ->
        PickerScreen(
            repository = repository,
            onBack = { nav.leave(entry) },
            onDone = { nav.popBackStack(Routes.HOME, inclusive = false) },
            onSignOut = signOut,
        )
    }
    composable(Routes.HISTORY) { entry ->
        HistoryScreen(
            repository = repository,
            onBack = { nav.leave(entry) },
            // Only while it's the screen showing, as for Members.
            onChangeMembers = {
                if (entry.lifecycle.currentState == Lifecycle.State.RESUMED) nav.navigate(Routes.fixMembers(it))
            },
            onSignOut = signOut,
        )
    }
    composable(Routes.FIX_MEMBERS) { entry ->
        val back = { if (nav.currentBackStackEntry == entry) nav.popBackStack() }
        PickerScreen(
            repository = repository,
            onBack = { back() },
            onDone = { back() },
            onSignOut = signOut,
            editing = Routes.fixing(entry.arguments),
        )
    }
    composable(Routes.MEMBERS) { entry ->
        MembersScreen(
            repository = repository,
            onBack = { nav.leave(entry) },
            // Only while it's the screen showing: a quick second tap would open a second editor.
            onOpenMember = {
                if (entry.lifecycle.currentState == Lifecycle.State.RESUMED) nav.navigate(Routes.editMember(it))
            },
            onSignOut = signOut,
        )
    }
    composable(Routes.EDIT_MEMBER) { entry ->
        // Only while it's the screen showing: a save that lands as the user leaves mustn't pop Members too.
        val back = { if (nav.currentBackStackEntry == entry) nav.popBackStack() }
        MemberEditorScreen(
            repository = repository,
            uuid = entry.arguments?.getString("uuid").orEmpty(),
            onBack = { back() },
            onSaved = { back() },
            onSignOut = signOut,
        )
    }
}

/**
 * The signed-out screens' ViewModel store, kept in the activity's so typed
 * input survives rotation, and emptied on sign-in.
 */
class SignedOutStore : ViewModel(), ViewModelStoreOwner {
    override val viewModelStore = ViewModelStore()

    fun reset() = viewModelStore.clear()

    override fun onCleared() = viewModelStore.clear()
}
