package org.foggyden.pluralware.shared.handoff

import android.content.Context
import com.google.android.gms.wearable.DataMap
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.tasks.await
import org.foggyden.pluralware.shared.settings.AppSettings
import org.foggyden.pluralware.shared.settings.RefreshInterval

/**
 * Phone→watch transport for [AppSettings] over the Wearable Data Layer.
 *
 * Mirrors [TokenHandoff], with one deliberate difference: the watch *keeps* the
 * settings DataItem instead of deleting it after reading. Settings are
 * latest-wins state the watch should retain, not a one-shot secret — and a
 * newly-paired watch picks up the current settings from the synced DataItem.
 */
object SettingsHandoff {
    /** Path the phone writes to and the watch listens on. */
    const val PATH = "/pluralware/settings"

    private const val KEY_POLL_SECONDS = "poll_seconds"
    private const val KEY_HIDE_NAMES = "hide_names"

    /** Push the current settings to all paired wear nodes. */
    suspend fun push(context: Context, settings: AppSettings) {
        val request = PutDataMapRequest.create(PATH).apply {
            write(settings, dataMap)
            setUrgent()
        }.asPutDataRequest()
        Wearable.getDataClient(context).putDataItem(request).await()
    }

    internal fun write(settings: AppSettings, map: DataMap) {
        map.putInt(KEY_POLL_SECONDS, settings.refreshInterval.seconds)
        map.putBoolean(KEY_HIDE_NAMES, settings.hideNames)
    }

    /** Pull settings out of a DataItem payload, falling back to defaults. */
    fun read(item: DataMapItem): AppSettings = read(item.dataMap)

    /** Whether the phone said to hide names, or null if its app is too old to say. */
    fun hideNames(item: DataMapItem): Boolean? =
        item.dataMap.run { if (containsKey(KEY_HIDE_NAMES)) getBoolean(KEY_HIDE_NAMES) else null }

    internal fun read(map: DataMap) = AppSettings(
        refreshInterval = RefreshInterval.fromSeconds(map.getInt(KEY_POLL_SECONDS, RefreshInterval.DEFAULT.seconds)),
        hideNames = map.getBoolean(KEY_HIDE_NAMES, false),
    )
}
