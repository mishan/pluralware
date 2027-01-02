package org.foggyden.pluralware.shared.notify

import kotlinx.serialization.Serializable
import org.foggyden.pluralware.shared.model.Member
import org.foggyden.pluralware.shared.model.MemberPrivacy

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

/**
 * With what [friend] may see of the [fronters] named to them: only what PluralKit shows everyone,
 * and no avatar its [shownFront] wouldn't show. A Discord avatar's address holds its account's ID,
 * which leads to the system, as any PluralKit ID does: those go only to a friend given links, and
 * not for a member PluralKit keeps off its lists. What won't fit in a push of the usual size is
 * left out, so its size tells whoever carries it nothing.
 */
internal fun SwitchPayload.detailed(friend: Friend.Private, fronters: List<Member>, config: SharingConfig): SwitchPayload {
    if (!friend.details && !friend.links) return this
    val named = fronters.filter { it.uuid in config.sharedMemberUuids }.map { member ->
        fun <T> T.ifPublic(part: MemberPrivacy, wanted: Boolean) = takeIf { wanted && part in member.publicParts }
        Fronter(
            name = member.displayLabel,
            pronouns = member.pronouns.ifPublic(MemberPrivacy.Pronouns, friend.details),
            color = member.color.takeIf { friend.details },
            avatar = member.avatarUrl.ifPublic(MemberPrivacy.Avatar, friend.details)?.takeIf { it.startsWith(AVATARS) },
            pk = member.id.ifPublic(MemberPrivacy.Visibility, friend.links),
        )
    }
    val bare = copy(pk = config.systemId.takeIf { friend.links })
    val full = bare.copy(front = named, more = named.isNotEmpty() && named.size < fronters.size)
    return listOf(full, full.copy(front = named.map { it.copy(avatar = null) }), bare)
        .firstOrNull { it.toBytes().size <= WebPushCrypto.USUAL_ROOM } ?: this
}
