package org.foggyden.pluralware.shared.notify

import kotlinx.serialization.Serializable

/** A fronter a system named to a follower, with what it let them see (docs/notifications-design.md §17). */
@Serializable
data class Fronter(
    val name: String,
    val pronouns: String? = null,
    /** Six hex digits. */
    val color: String? = null,
    val avatar: String? = null,
    /** Short PluralKit ID. */
    val pk: String? = null,
) {
    val profile: String? get() = pk?.let { "$PROFILES/m/$it" }
}

/** Who a followed system's latest switch named. */
@Serializable
data class Front(
    val named: List<Fronter> = emptyList(),
    /** Someone who wasn't named is fronting too. */
    val more: Boolean = false,
    /** The system's short PluralKit ID. */
    val pk: String? = null,
) {
    val profile: String? get() = pk?.let { "$PROFILES/s/$it" }
}

private const val PROFILES = "https://dash.pluralkit.me/profile"
private const val AVATARS = "https://cdn.pluralkit.me/"
private val PK_ID = Regex("[a-z]{5,6}")
private val COLOR = Regex("[0-9a-fA-F]{6}")

/**
 * What to show of who's in front, without anything that isn't what it should be; null if that's
 * nothing. An avatar on any other server could tell whoever runs it when a follower looks, and where from.
 */
fun SwitchPayload.shownFront(): Front? = Front(
    named = front.map { fronter ->
        fronter.copy(
            pronouns = fronter.pronouns?.takeIf(String::isNotBlank),
            color = fronter.color?.takeIf(COLOR::matches),
            avatar = fronter.avatar?.takeIf { it.startsWith(AVATARS) },
            pk = fronter.pk?.takeIf(PK_ID::matches),
        )
    },
    more = more && front.isNotEmpty(),
    pk = pk?.takeIf(PK_ID::matches),
).takeIf { it != Front() }
