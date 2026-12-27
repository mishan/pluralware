package org.foggyden.pluralware.mobile.following

import android.app.Activity
import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.foggyden.pluralware.mobile.sharing.shareText
import org.foggyden.pluralware.shared.notify.Follow
import org.foggyden.pluralware.shared.notify.FollowEvent
import org.foggyden.pluralware.shared.notify.FollowingStore
import org.foggyden.pluralware.shared.notify.Invite
import org.unifiedpush.android.connector.UnifiedPush

/**
 * Following other systems: accept an invite, register for pushes through the
 * person's UnifiedPush distributor, and hand back a follow code
 * (docs/notifications-design.md §4.1, §4.4). It belongs to the whole app, not
 * one screen: registering goes on after Follow has given way to the next.
 */
class FollowingViewModel(
    private val store: FollowingStore,
    private val appContext: Context,
) : ViewModel() {

    val follows: StateFlow<List<Follow>> = store.follows

    private val _inviteError = MutableStateFlow<String?>(null)
    val inviteError: StateFlow<String?> = _inviteError.asStateFlow()

    fun history(instance: String): Flow<List<FollowEvent>> = store.history(instance)

    fun clearInviteError() {
        _inviteError.value = null
    }

    /**
     * Follows the system in [inviteText]. Needs an [Activity] because picking a
     * distributor may show a chooser. Returns whether the invite was valid;
     * [onFollowed] gets the follow's instance once it's saved.
     */
    fun follow(activity: Activity, inviteText: String, myName: String, onFollowed: (String) -> Unit): Boolean {
        val invite = Invite.parse(inviteText)
        if (invite == null) {
            _inviteError.value = "That isn't a PluralWare invite."
            return false
        }
        _inviteError.value = null
        val follow = Follow(
            instance = UUID.randomUUID().toString(),
            system = invite.system,
            vapid = invite.vapid,
            myName = myName.trim().ifEmpty { "A friend" },
        )
        viewModelScope.launch {
            store.upsert(follow)
            onFollowed(follow.instance)
            register(activity, follow)
        }
        return true
    }

    /** Tries registering again, e.g. after installing a distributor, or once one dropped it. */
    fun retry(activity: Activity, follow: Follow) {
        viewModelScope.launch {
            store.update(follow.instance) { it.copy(problem = null, stopped = false) }
            register(activity, follow)
        }
    }

    /** Offers the follow code to whichever app they'll send it with. A changed code then stops nagging. */
    fun sendCode(context: Context, follow: Follow) {
        val code = follow.followCode ?: return
        shareText(context, followCodeMessage(code, follow.codeChanged))
        if (!follow.codeChanged) return
        viewModelScope.launch { store.update(follow.instance) { it.copy(codeChanged = false) } }
    }

    fun unfollow(follow: Follow) {
        UnifiedPush.unregister(appContext, follow.instance)
        viewModelScope.launch {
            store.remove(follow.instance)
            FollowNotifications.cancel(appContext, follow.instance)
        }
    }

    /** The endpoint and keys arrive later, in [FollowPushService.onNewEndpoint]. */
    private fun register(activity: Activity, follow: Follow) {
        UnifiedPush.tryUseCurrentOrDefaultDistributor(activity) { ok ->
            if (ok) {
                UnifiedPush.register(appContext, follow.instance, vapid = follow.vapid)
            } else {
                viewModelScope.launch { store.update(follow.instance) { it.copy(problem = NO_DISTRIBUTOR) } }
            }
        }
    }

    class Factory(
        private val store: FollowingStore,
        private val appContext: Context,
    ) : androidx.lifecycle.ViewModelProvider.Factory by viewModelFactory({
        initializer { FollowingViewModel(store, appContext) }
    })

    private companion object {
        const val NO_DISTRIBUTOR =
            "No push distributor found. Install one, such as the ntfy app, then tap Try again."
    }
}

/** What goes with a follow code. For a [changed] one, a second entry would leave the old one failing. */
internal fun followCodeMessage(code: String, changed: Boolean): String {
    val where = if (changed) {
        "Here's my new PluralWare follow code. In PluralWare, open Settings, then Friends, tap my name, " +
            "and paste it under Enter a new follow code."
    } else {
        "Here's my PluralWare follow code. In PluralWare, open Settings, then Friends, and tap Enter a follow code."
    }
    return "$where\n\n$code"
}
