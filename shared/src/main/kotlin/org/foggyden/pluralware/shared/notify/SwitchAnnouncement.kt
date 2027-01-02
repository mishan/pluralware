package org.foggyden.pluralware.shared.notify

import java.time.Instant
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.foggyden.pluralware.shared.model.Switch
import org.foggyden.pluralware.shared.ui.listOfNames

/**
 * What friends are told about a switch (docs/notifications-design.md §6).
 * Members not in the shared set are never named; however many there are, they
 * read as "someone", so the text doesn't give away how many are hidden.
 */
object SwitchAnnouncement {
    private const val CORRECTION = "Correction: "

    /**
     * Said when a fix changed who's fronting now: Simple-mode friends keep
     * both messages, so this one says it replaces the other.
     */
    fun correction(front: Switch?, sharedMemberUuids: Set<String>): String {
        val text = textOf(front, sharedMemberUuids)
        // A name keeps its capital; "Someone…" and "Switched out" read on in lower case.
        val named = front != null && front.members.any { it.uuid in sharedMemberUuids }
        return CORRECTION + if (named) text else text.replaceFirstChar { it.lowercase() }
    }

    /** Whether an announcement is a [correction], the only thing in a push that says so. */
    fun isCorrection(text: String): Boolean = text.startsWith(CORRECTION)

    /** [text], with no switch at all reading as switched out. */
    fun textOf(front: Switch?, sharedMemberUuids: Set<String>): String =
        if (front == null) "Switched out" else text(front, sharedMemberUuids)

    fun text(switch: Switch, sharedMemberUuids: Set<String>): String {
        if (switch.isSwitchOut) return "Switched out"
        val named = switch.members.filter { it.uuid in sharedMemberUuids }.map { it.displayLabel }
        val anyHidden = named.size < switch.members.size
        return when {
            named.isEmpty() -> "Someone is fronting"
            anyHidden -> "${listOfNames(named + "someone else")} are fronting"
            named.size == 1 -> "${named[0]} is fronting"
            else -> "${listOfNames(named)} are fronting"
        }
    }
}

/**
 * The plaintext of a Private-mode push (§4.2). The receiver shows [text] under
 * [system], notes [switchedAt], and replaces its previous notification for the
 * system.
 */
@Serializable
data class SwitchPayload(
    val system: String,
    val text: String,
    /** ISO-8601 instant. */
    val switchedAt: String,
    val v: Int = 1,
    /** A message sent to try the connection, not a switch. */
    val test: Boolean = false,
    /**
     * Tells a correction from an equal one before it: a switch fixed to someone, away and
     * back again has the same time and text twice. Switches have none, being told once.
     */
    val id: String? = null,
    /** False asks the receiver to keep only the latest switch. One from before this, or that won't, keeps them all. */
    val history: Boolean = true,
    /** Who [text] names, with what this friend may see of them. [shownFront] is what to show. */
    val front: List<Fronter> = emptyList(),
    val more: Boolean = false,
    /** The system's short PluralKit ID. */
    val pk: String? = null,
) {
    fun toBytes(): ByteArray = json.encodeToString(serializer(), this).toByteArray()

    val switchedAtInstant: Instant? get() = runCatching { Instant.parse(switchedAt) }.getOrNull()

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun of(title: String, switch: Switch, sharedMemberUuids: Set<String>) = SwitchPayload(
            system = title,
            text = SwitchAnnouncement.text(switch, sharedMemberUuids),
            switchedAt = switch.timestamp.toString(),
        )

        const val TEST_TEXT = "Test from PluralWare. If you can read this, notifications work."

        fun testMessage(title: String, now: Instant) =
            SwitchPayload(system = title, text = TEST_TEXT, switchedAt = now.toString(), test = true)

        /** With nobody's switch left to date it ([front] null), it's dated [now]. */
        fun correction(title: String, front: Switch?, sharedMemberUuids: Set<String>, now: Instant) = SwitchPayload(
            system = title,
            text = SwitchAnnouncement.correction(front, sharedMemberUuids),
            switchedAt = (front?.timestamp ?: now).toString(),
            id = UUID.randomUUID().toString(),
        )

        /** With a front that won't read, still its words. */
        fun fromBytes(bytes: ByteArray): SwitchPayload? = runCatching {
            val sent = json.parseToJsonElement(String(bytes)).jsonObject
            runCatching { json.decodeFromJsonElement(serializer(), sent) }
                .getOrElse { json.decodeFromJsonElement(serializer(), JsonObject(sent - setOf("front", "more", "pk"))) }
        }.getOrNull()
    }
}
