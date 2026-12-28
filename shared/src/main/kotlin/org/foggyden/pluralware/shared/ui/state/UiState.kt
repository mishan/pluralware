package org.foggyden.pluralware.shared.ui.state

import java.io.IOException
import java.time.Instant
import org.foggyden.pluralware.shared.api.PluralKitHttpException
import org.foggyden.pluralware.shared.model.Member
import org.foggyden.pluralware.shared.model.Switch
import org.foggyden.pluralware.shared.repository.PkResult

/** Generic three-state container used by simple screens. */
sealed interface UiState<out T> {
    data object Loading : UiState<Nothing>
    /**
     * [unauthorized] means PluralKit rejected the token: retrying can't help,
     * so the screen offers a sign-out instead.
     */
    data class Error(val message: String, val unauthorized: Boolean = false) : UiState<Nothing>
    data class Content<T>(val value: T) : UiState<T>
}

/** The error state for a failed call, worded for why it failed. */
fun PkResult.Failure.toUiError(fallback: String): UiState.Error =
    UiState.Error(message = error.userMessage(fallback), unauthorized = isUnauthorized)

private fun Throwable.userMessage(fallback: String): String {
    val http = this as? PluralKitHttpException
    return when {
        http?.isUnauthorized == true ->
            "PluralKit no longer accepts this token. Sign out, then connect again."
        http?.isRateLimited == true -> "PluralKit is busy. Try again in a minute."
        this is IOException -> "Couldn't reach PluralKit. Check your connection and try again."
        http != null && http.statusCode >= 500 -> "PluralKit is having trouble. Try again in a minute."
        else -> http?.reason?.takeIf { it.isNotBlank() } ?: fallback
    }
}

/**
 * Home screen state: the current switch plus, for each fronter, how long
 * they have been continuously fronting across switches.
 */
data class FrontersState(
    val switch: Switch?,
    val streaks: Map<String, FronterStreak> = emptyMap(),
    /** True while a background/manual refresh is in flight over existing content. */
    val refreshing: Boolean = false,
    /** The last refresh didn't work, so what's shown may be old. */
    val refreshFailed: Boolean = false,
)

/**
 * How long a single member has been continuously fronting.
 *
 * [since] is the timestamp of the oldest switch in the contiguous run (going
 * back through history) where they were a fronter. If they just joined the
 * front, it equals the current switch's own timestamp.
 *
 * [truncated] is true when we ran out of history while the member was still
 * fronting — i.e. the streak might have started earlier than [since] but our
 * fetch window cuts off there. UI renders this as a ">" prefix on the
 * duration so the uncertainty is visible.
 */
data class FronterStreak(
    val since: Instant,
    val truncated: Boolean = false,
)

/** The picker's groups of members, in the order they're listed. */
enum class MemberGroup { Fronting, Recent, Others }

/** Member-picker has a richer state: content + the user's working selection. */
data class PickerState(
    val members: UiState<List<Member>> = UiState.Loading,
    /**
     * Selected members in front order. Order is significant: index 0 is the
     * primary fronter PluralKit uses for proxying. An empty list means a
     * switch-out (nobody fronting).
     */
    val selectedUuids: List<String> = emptyList(),
    val submitting: Boolean = false,
    /** True once we've fetched current fronters and applied them as the initial selection. */
    val seeded: Boolean = false,
    /** Set briefly after a successful switch so the screen can flash confirmation before navigating away. */
    val confirmed: Boolean = false,
    /** A confirmed switch can still be undone; nothing has been sent. */
    val canUndo: Boolean = false,
    /** Who was picked for a save that didn't get through and can be tried again; null when there's none. */
    val unsent: List<Member>? = null,
    /**
     * Who was fronting (or in the switch being changed) as the picker opened, and who else was
     * recently. Not who's picked: rows mustn't move under a finger.
     */
    val fronting: List<String> = emptyList(),
    val recent: List<String> = emptyList(),
) {
    /** The members in the order to list them; a group with nobody in it is left out. */
    val groups: Map<MemberGroup, List<Member>>
        get() {
            val all = (members as? UiState.Content)?.value.orEmpty()
            val byUuid = all.associateBy { it.uuid }
            return mapOf(
                MemberGroup.Fronting to fronting.mapNotNull(byUuid::get),
                MemberGroup.Recent to recent.mapNotNull(byUuid::get),
                MemberGroup.Others to all.filter { it.uuid !in fronting && it.uuid !in recent },
            ).filterValues { it.isNotEmpty() }
        }

    /** The picked members, in front order. */
    val selected: List<Member>
        get() = (members as? UiState.Content)?.value.orEmpty().associateBy { it.uuid }.let { selectedUuids.mapNotNull(it::get) }
}
