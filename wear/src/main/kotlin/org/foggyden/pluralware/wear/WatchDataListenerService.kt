package org.foggyden.pluralware.wear

import android.content.Context
import android.net.Uri
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.foggyden.pluralware.shared.handoff.SettingsHandoff
import org.foggyden.pluralware.shared.handoff.SharingHandoff
import org.foggyden.pluralware.shared.handoff.MemberSync
import org.foggyden.pluralware.shared.handoff.SwitchSync
import org.foggyden.pluralware.shared.handoff.TokenHandoff
import org.foggyden.pluralware.shared.notify.EncryptedSharingStore
import org.foggyden.pluralware.shared.repository.EncryptedTokenStore
import org.foggyden.pluralware.shared.settings.LocalSettingsStore
import org.foggyden.pluralware.wear.complication.FronterSurfaces

/**
 * Receives data the phone pushes over the Wearable Data Layer:
 *  - the PluralKit token ([TokenHandoff.PATH]) — persisted (or cleared, on a
 *    sign-out), then the DataItem is deleted (it's a secret; minimize its
 *    lifetime on disk).
 *  - friend sharing ([SharingHandoff.PATH]) — persisted encrypted, then the
 *    DataItem is deleted, like the token.
 *  - app settings ([SettingsHandoff.PATH]) — persisted and *kept* (latest-wins
 *    state the watch should retain across syncs and reboots).
 *  - friends the phone found gone ([SharingHandoff.STATUS_PATH]) — stored
 *    apart from the watch's own, so its sends skip them too. Kept.
 *  - the phone's current switch ([SwitchSync.PATH]) — handed to the open app,
 *    if any, and used to refresh the complication and tile. Kept: it's the
 *    phone's latest state, and holds no names or secrets.
 *  - a member edited on the phone ([MemberSync.PATH]) — the same: the open
 *    app drops its member caches, and the complication and tile refresh.
 *
 * Wear OS binds to this service whenever a relevant DataItem changes;
 * [catchUpWithPhone] covers items written before the app was installed.
 */
class WatchDataListenerService : WearableListenerService() {

    override fun onDataChanged(events: DataEventBuffer) {
        // Snapshot into a list before suspending — the buffer is released as
        // soon as this method returns and accessing it after is undefined.
        val changed = events
            .filter { it.type == DataEvent.TYPE_CHANGED }
            .map { it.dataItem.uri to DataMapItem.fromDataItem(it.dataItem) }

        // The callback runs on a worker thread, so blocking is fine.
        runBlocking { receiveFromPhone(applicationContext, changed) }
    }
}

/** Acts on what the phone wrote: see [WatchDataListenerService]. */
internal suspend fun receiveFromPhone(context: Context, changed: List<Pair<Uri, DataMapItem>>) {
    val tokenItems = changed.filter { (uri, _) -> uri.path == TokenHandoff.PATH }
    val settingsItems = changed.filter { (uri, _) -> uri.path == SettingsHandoff.PATH }
    val sharingItems = changed.filter { (uri, _) -> uri.path == SharingHandoff.PATH }
    val statusItems = changed.filter { (uri, _) -> uri.path == SharingHandoff.STATUS_PATH }
    val switchItems = changed.filter { (uri, _) -> uri.path == SwitchSync.PATH }
    val memberItems = changed.filter { (uri, _) -> uri.path == MemberSync.PATH }
    if (listOf(tokenItems, settingsItems, sharingItems, statusItems, switchItems, memberItems).all { it.isEmpty() }) return

    // Before the token, which has the complication and tile ask who's fronting:
    // they have to know by then whether to say.
    if (settingsItems.isNotEmpty()) settingsLock.withLock { applySettings(context, settingsItems.map { it.second }) }
    if (tokenItems.isNotEmpty()) {
        val store = EncryptedTokenStore.get(context)
        val dataClient = Wearable.getDataClient(context)
        tokenItems.forEach { (uri, item) ->
            when (val message = TokenHandoff.read(item)) {
                is TokenHandoff.Message.Connect -> store.setToken(message.token)
                TokenHandoff.Message.SignOut -> {
                    store.clear()
                    // Sharing belongs to the system that just signed out.
                    EncryptedSharingStore.get(context).clear()
                }
                null -> Unit
            }
            // Delete even an unreadable item, so nothing token-shaped is
            // left behind. Best-effort; if it fails the next push replaces it.
            runCatching { dataClient.deleteDataItems(uri).await() }
        }
        // Paired, re-paired or signed out: the complication and tile
        // must drop the old system's line and ask again.
        FronterSurfaces.onTokenChanged(context)
    }
    if (sharingItems.isNotEmpty()) {
        // Holds secrets (VAPID key, follow codes): store encrypted, then
        // delete, as for the token. Latest wins.
        val dataClient = Wearable.getDataClient(context)
        SharingHandoff.read(sharingItems.last().second)?.let {
            EncryptedSharingStore.get(context).set(it)
        }
        sharingItems.forEach { (uri, _) -> runCatching { dataClient.deleteDataItems(uri).await() } }
    }
    if (statusItems.isNotEmpty()) {
        // After the config above, so marks for friends it removes are dropped.
        SharingHandoff.receiveStatus(context, statusItems.map { (uri, item) -> uri.host to item.dataMap })
    }
    // Last, each on its own: they read encrypted stores, and a throw in
    // one mustn't cost the items before it or the other, which the
    // Data Layer won't deliver again.
    if (switchItems.isNotEmpty()) {
        val items = switchItems.map { (uri, item) -> uri.host to item.dataMap }
        runCatching {
            SwitchSync.fromOtherDevice(context, items).forEach { notice ->
                SwitchSync.deliver(notice)
                FronterSurfaces.onRemoteSwitch(context, notice)
            }
        }
    }
    if (memberItems.isNotEmpty()) {
        val items = memberItems.map { (uri, item) -> uri.host to item.dataMap }
        runCatching {
            MemberSync.fromOtherDevice(context, items).forEach { notice ->
                MemberSync.deliver(notice)
                FronterSurfaces.onRemoteMemberEdit(context, notice)
            }
        }
    }
}

/**
 * Acts on a token, sharing or settings the phone wrote before this app could
 * hear of it: a watch app installed after the phone connected sees no change
 * for an item already on the watch.
 */
suspend fun catchUpWithPhone(context: Context) {
    settingsLock.withLock { readBackSettings(context) }
    val items = listOf(TokenHandoff.PATH, SharingHandoff.PATH).flatMap { itemsAt(context, it).orEmpty() }
    if (items.isNotEmpty()) receiveFromPhone(context, items)
}

/** What's at [path] now, or null if it can't be read. */
private suspend fun itemsAt(context: Context, path: String): List<Pair<Uri, DataMapItem>>? = try {
    val buffer = Wearable.getDataClient(context).getDataItems(Uri.Builder().scheme("wear").path(path).build()).await()
    try {
        buffer.map { it.uri to DataMapItem.fromDataItem(it) }
    } finally {
        buffer.release()
    }
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    null
}

// Held from reading settings to storing them, so older ones can't land over newer.
private val settingsLock = Mutex()

private suspend fun applySettings(context: Context, items: List<DataMapItem>) {
    LocalSettingsStore.get(context).setRefreshInterval(SettingsHandoff.read(items.last()).refreshInterval)
    // The last that says: another phone's app may be too old to.
    items.mapNotNull(SettingsHandoff::hideNames).lastOrNull()?.let { storeHideNames(context, it) }
}

private suspend fun storeHideNames(context: Context, hide: Boolean) {
    val store = LocalSettingsStore.get(context)
    // Until it's known, names may have been hidden for want of an answer.
    val changed = !store.knowsHideNames || hide != store.getSettings().hideNames
    store.setHideNames(hide)
    if (changed) FronterSurfaces.onHideNamesChanged(context)
}

/** Applies the settings the phone keeps here, whenever they came. False if they can't be read. */
private suspend fun readBackSettings(context: Context): Boolean {
    val items = withTimeoutOrNull(SETTINGS_WAIT_MILLIS) { itemsAt(context, SettingsHandoff.PATH) } ?: return false
    val store = LocalSettingsStore.get(context)
    items.lastOrNull()?.let { (_, item) -> store.setRefreshInterval(SettingsHandoff.read(item).refreshInterval) }
    // A phone used before may have left one too, and they come in no order: any that hides, hides.
    val answers = items.mapNotNull { (_, item) -> SettingsHandoff.hideNames(item) }
    if (!store.knowsHideNames && answers.isNotEmpty()) storeHideNames(context, answers.any { it })
    return true
}

/**
 * Whether the complication and tile must leave names out. If the phone's answer was never
 * stored, it's looked for in the item the phone keeps here: a version of this app from before
 * the setting, or none at all, may have been here when it came, and the same settings sent
 * again don't arrive. Unable to look, they're left out.
 */
internal suspend fun hidesNames(context: Context): Boolean {
    val store = withContext(Dispatchers.IO) { LocalSettingsStore.get(context) }
    val sure = store.knowsHideNames || settingsLock.withLock { store.knowsHideNames || readBackSettings(context) }
    return !sure || store.getSettings().hideNames
}

private const val SETTINGS_WAIT_MILLIS = 2_000L
