package org.foggyden.pluralware.shared.model

import java.time.Instant
import kotlinx.serialization.Serializable

/**
 * A PluralKit system member, reduced to the fields the watch UI actually uses.
 *
 * Intentionally narrower than the full API model — adding fields later is cheap,
 * but every field here is one we promise to keep stable for the UI.
 */
@Serializable
data class Member(
    val id: String,           // 5–6 char short ID (the user-facing one).
    val uuid: String,         // Stable UUID; what we send to the API.
    val name: String,
    val displayName: String?, // Falls back to [name] when absent.
    val pronouns: String?,
    val color: String?,       // Hex without leading '#'.
    val avatarUrl: String?,
    val description: String? = null,
    /** "YYYY-MM-DD"; year 0004 means PluralKit keeps it without a year. */
    val birthday: String? = null,
    val proxyTags: List<ProxyTag> = emptyList(),
    /** Other names the member goes by, as PluralKit's alias command sets them. */
    val aliases: List<String> = emptyList(),
    /** The parts of this member PluralKit shows only to its system. */
    val privateParts: Set<MemberPrivacy> = emptySet(),
    /** Whether PluralKit said what's private. It tells only the system itself, so [privateParts] can be empty for not knowing. */
    val privacyKnown: Boolean = false,
) {
    /** What the watch should actually render. */
    val displayLabel: String get() = displayName ?: name

    /**
     * PluralKit visibility is private. Friend sharing reads it: such
     * members start out unshared (docs/notifications-design.md §6).
     */
    val isPrivate: Boolean get() = MemberPrivacy.Visibility in privateParts

    /** Whether PluralKit shows [part] to everyone, as far as we were told. */
    fun isPublic(part: MemberPrivacy): Boolean = privacyKnown && part !in privateParts
}

/** Each part of a member PluralKit can keep private, by its key in the API's privacy object. */
enum class MemberPrivacy(val apiKey: String) {
    Visibility("visibility"),
    Name("name_privacy"),
    Description("description_privacy"),
    Birthday("birthday_privacy"),
    Pronouns("pronoun_privacy"),
    Avatar("avatar_privacy"),
    Banner("banner_privacy"),
    Metadata("metadata_privacy"),
    ProxyTags("proxy_privacy"),
    Aliases("alias_privacy"),
}

/** What marks a message as this member's in Discord: `prefix` + text + `suffix`, either one optional. */
@Serializable
data class ProxyTag(val prefix: String?, val suffix: String?)

/**
 * A switch — who is fronting and when it started.
 * Empty [members] means a switch-out (nobody fronting).
 */
data class Switch(
    val uuid: String,
    val timestamp: Instant,
    val members: List<Member>,
) {
    val isSwitchOut: Boolean get() = members.isEmpty()
}

/** Minimal system info, enough to confirm "yes the token works" on the auth screen. */
data class SystemInfo(
    val id: String,
    val uuid: String,
    val name: String?,
    val tag: String?,
    /** PluralKit front privacy is private; friend sharing warns before going ahead. */
    val frontIsPrivate: Boolean = false,
)
