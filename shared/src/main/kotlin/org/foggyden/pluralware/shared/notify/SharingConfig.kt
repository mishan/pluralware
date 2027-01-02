package org.foggyden.pluralware.shared.notify

import java.security.SecureRandom
import java.util.UUID
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.elementNames
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

/**
 * Everything the watch needs to tell friends about a switch. The phone owns it
 * (Settings edits it) and hands a copy to the watch, which sends.
 * See docs/notifications-design.md.
 *
 * It holds secrets — the VAPID private key, friends' follow codes, the ntfy
 * token — so both devices keep it in encrypted storage only.
 */
@Serializable
data class SharingConfig(
    /** Notification title friends see, e.g. the system name. */
    val title: String = DEFAULT_TITLE,
    /** Members who may be named; everyone else collapses into "someone". */
    val sharedMemberUuids: Set<String> = emptySet(),
    @Serializable(with = KnownFriends::class) val friends: List<Friend> = emptyList(),
    /** Signs Private-mode pushes; generated on first invite (§4.3). */
    val vapid: VapidKeys? = null,
    /** Carries Simple-mode messages. */
    val ntfy: NtfyServer? = null,
    /** The optional phase C relay (§10). */
    val relay: RelaySettings? = null,
    /** The system's short PluralKit ID, for friends given links. */
    val systemId: String? = null,
) {
    val isSharing: Boolean get() = friends.isNotEmpty()

    /** The relay sends instead of the apps, so friends never get a switch twice (§7). */
    val relaySends: Boolean get() = relay?.enabled == true

    /** Whether the app, on the watch or the phone, tells friends about the switches it registers. */
    val appSends: Boolean get() = isSharing && !relaySends

    /**
     * The copy the watch gets: everything it sends with, but of the relay only
     * whether it's on. The relay's admin secret and PluralKit's signing token
     * have no business on the watch or in the Data Layer.
     */
    fun forWatch(): SharingConfig = copy(
        relay = relay?.let { RelaySettings(url = "", adminSecret = "", webhookPath = "", enabled = it.enabled) },
    )

    fun toJson(): String = json.encodeToString(serializer(), this)

    companion object {
        const val DEFAULT_TITLE = "PluralWare"

        private val json = Json { ignoreUnknownKeys = true }

        fun fromJson(text: String): SharingConfig = json.decodeFromString(serializer(), text)
    }
}

/** Someone who receives this system's switches, in one of the two delivery modes. */
@Serializable
sealed interface Friend {
    val id: String
    val label: String

    /** Encrypted Web Push to the friend's own device (§4). */
    @Serializable
    @SerialName("private")
    data class Private(
        override val id: String,
        override val label: String,
        val followCode: FollowCode,
        /** Whether their app may list past switches. On for friends from before this could be chosen; off for new ones. */
        val history: Boolean = true,
        /** Whether they're sent the avatar, pronouns and color of each member named to them. */
        val details: Boolean = false,
        /** Whether they're sent PluralKit IDs, which lead to everything public there. */
        val links: Boolean = false,
    ) : Friend

    /** Plain messages on an ntfy topic (§5). */
    @Serializable
    @SerialName("simple")
    data class Simple(
        override val id: String,
        override val label: String,
        val topic: String,
    ) : Friend

    /** Messages posted to a Discord channel through one of its webhooks (§15). */
    @Serializable
    @SerialName("discord")
    data class Discord(
        override val id: String,
        override val label: String,
        val webhookId: String,
        val webhookToken: String,
    ) : Friend

    fun withId(id: String): Friend = when (this) {
        is Private -> copy(id = id)
        is Simple -> copy(id = id)
        is Discord -> copy(id = id)
    }

    companion object {
        fun newId(): String = UUID.randomUUID().toString()
    }
}

/** A system's VAPID key pair, base64url: the 65-byte uncompressed P-256 point and the 32-byte scalar. */
@Serializable
data class VapidKeys(
    val publicKey: String,
    val privateKey: String,
)

/**
 * The user's relay (§10). [adminSecret] is the one set when deploying it;
 * [webhookPath] is the unguessable path PluralKit posts to; [signingToken]
 * is what PluralKit showed when the webhook was set.
 */
@Serializable
data class RelaySettings(
    val url: String,
    val adminSecret: String,
    val webhookPath: String = newWebhookPath(),
    val signingToken: String? = null,
    val enabled: Boolean = false,
) {
    /** What to give PluralKit's `pk;s webhook` command. */
    val webhookUrl: String get() = url.trimEnd('/') + "/pk/" + webhookPath

    companion object {
        private val random = SecureRandom()

        fun newWebhookPath(): String = B64.encode(ByteArray(18).also(random::nextBytes))
    }
}

/** An ntfy server for Simple mode; [accessToken] only on a server with accounts (§5.1). */
@Serializable
data class NtfyServer(
    val baseUrl: String,
    val accessToken: String? = null,
)

/** Simple-mode topic names: `pw_` and 20 random `[a-z0-9]` characters, about 100 bits (§5.2). */
object NtfyTopics {
    private const val ALPHABET = "abcdefghijklmnopqrstuvwxyz0123456789"
    private const val LENGTH = 20
    private val random = SecureRandom()

    fun generate(): String = buildString {
        append("pw_")
        repeat(LENGTH) { append(ALPHABET[random.nextInt(ALPHABET.length)]) }
    }

    /** `https://server/topic`: what the friend subscribes to. */
    fun url(server: NtfyServer, topic: String): String = server.baseUrl.trimEnd('/') + "/" + topic
}

/**
 * Friends as stored, skipping any of a type this version doesn't know (one a
 * newer phone added), so the rest of the config still reads. A friend of a
 * known type that won't read still fails it, rather than being lost unnoticed.
 *
 * A skipped friend isn't written back: a config saved by this version leaves
 * it out. Only the phone saves its own config, so that loses it only on a
 * phone downgraded below the version that added the type, which is accepted.
 */
internal object KnownFriends : KSerializer<List<Friend>> {
    private val list = ListSerializer(Friend.serializer())
    override val descriptor: SerialDescriptor = list.descriptor

    private val KNOWN_TYPES = Friend.serializer().descriptor.getElementDescriptor(1).elementNames.toSet()

    override fun serialize(encoder: Encoder, value: List<Friend>) = list.serialize(encoder, value)

    override fun deserialize(decoder: Decoder): List<Friend> {
        val input = decoder as? JsonDecoder ?: return list.deserialize(decoder)
        return input.decodeJsonElement().jsonArray
            .filter { (it.jsonObject["type"] as? JsonPrimitive)?.content in KNOWN_TYPES }
            .map { input.json.decodeFromJsonElement(Friend.serializer(), it) }
    }
}
