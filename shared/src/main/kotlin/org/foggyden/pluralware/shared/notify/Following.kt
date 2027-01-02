package org.foggyden.pluralware.shared.notify

import android.content.Context
import android.content.SharedPreferences
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.foggyden.pluralware.shared.repository.EncryptedPrefs

/**
 * A system this person follows, on the receiving side of Private mode
 * (docs/notifications-design.md §4.4). One UnifiedPush registration each,
 * keyed by [instance].
 */
@Serializable
data class Follow(
    val instance: String,
    val system: String,
    /** The system's VAPID public key, from the invite. */
    val vapid: String,
    /** How this person is named to the system. */
    val myName: String,
    /** Encoded [FollowCode] to send back, once the distributor has given us an endpoint. */
    val followCode: String? = null,
    /**
     * The distributor moved us to a new endpoint after the code was sent, so
     * the system still has the old one and its pushes no longer arrive. Cleared
     * when the new code is shared.
     */
    val codeChanged: Boolean = false,
    /** Why registering failed, if it did. */
    val problem: String? = null,
    /** The distributor dropped the registration: nothing arrives until it's followed again. */
    val stopped: Boolean = false,
    val lastText: String? = null,
    /** A test from the system arrived, so it has the follow code though no switch has come. */
    val reached: Boolean = false,
    /** They asked for only the latest switch to be kept. */
    val noHistory: Boolean = false,
    /** ISO-8601; when the system's latest switch happened. */
    val lastSwitchedAt: String? = null,
    /** ISO-8601; see [newest]. */
    val newestAt: String? = null,
    /** Who [lastText] names, if they share more than words. */
    val front: Front? = null,
) {
    /**
     * With the [code] a registration gave us. A different one from before means
     * the system's copy of the old one no longer works.
     */
    fun registered(code: String): Follow = copy(
        followCode = code,
        problem = null,
        stopped = false,
        codeChanged = codeChanged || (followCode != null && followCode != code),
    )

    /** With its registration dropped. The next one needs a new code sent, whatever it is. */
    fun unregistered(): Follow = copy(stopped = true, followCode = null, codeChanged = codeChanged || lastText != null || reached)

    internal fun shows(event: FollowEvent) = event.text == lastText && event.switchedAt == lastSwitchedAt

    /** When the newest of all they've told happened, [events] and any no longer kept. */
    internal fun newest(events: List<FollowEvent>): Instant? =
        (events.map { it.switchedAt } + listOfNotNull(lastSwitchedAt, newestAt)).mapNotNull(::instantOrNull).maxOrNull()
}

/** One thing a followed system told us: the worded announcement, since that's all a push has. */
@Serializable
data class FollowEvent(
    val text: String,
    /** ISO-8601, as the system sent it. */
    val switchedAt: String,
    /** Epoch millis. What orders the history: a correction's [switchedAt] can be older than what it corrects. */
    val receivedAt: Long,
    /** [SwitchPayload.id]. */
    val id: String? = null,
) {
    val switchedAtInstant: Instant? get() = instantOrNull(switchedAt)

    /** Whether this is [other] delivered again, or told by both the relay and an app. */
    internal fun repeats(other: FollowEvent): Boolean =
        switchedAt == other.switchedAt && text == other.text && id == other.id
}

/** What to keep of a push; null for a test, which isn't a switch. */
fun SwitchPayload.followEvent(receivedAt: Long): FollowEvent? =
    if (test) null else FollowEvent(text, switchedAt, receivedAt, id)

private fun instantOrNull(iso: String): Instant? = runCatching { Instant.parse(iso) }.getOrNull()

/** The systems this person follows, and what each has told them. It holds follow codes, which carry auth secrets. */
interface FollowingStore {
    val follows: StateFlow<List<Follow>>

    /** What a followed system has told us, newest first. */
    fun history(instance: String): Flow<List<FollowEvent>>
    suspend fun upsert(follow: Follow)
    suspend fun update(instance: String, transform: (Follow) -> Follow)

    /**
     * Keeps [event] in the system's history, and shows it as its latest unless
     * something newer is. Whether it's now the latest, and so worth telling.
     * Null for a test, which isn't a switch. Without [history], only the
     * latest is kept, and any before it are deleted. [front] is who [event] names.
     */
    suspend fun received(instance: String, event: FollowEvent?, history: Boolean = true, front: Front? = null): Boolean

    /** Forgets the follow and its history. */
    suspend fun remove(instance: String)
}

/** Production [FollowingStore], over encrypted preferences. Process-wide singleton via [get]. */
class EncryptedFollowingStore(private val prefs: SharedPreferences) : FollowingStore {

    private val mutex = Mutex()
    private val _follows = MutableStateFlow(read())
    override val follows: StateFlow<List<Follow>> = _follows.asStateFlow()
    private val historyWrites = MutableStateFlow(0)

    override fun history(instance: String): Flow<List<FollowEvent>> =
        historyWrites.map { readHistory(instance) }.distinctUntilChanged().flowOn(Dispatchers.IO)

    override suspend fun upsert(follow: Follow) = write { it.upserting(follow) }

    override suspend fun update(instance: String, transform: (Follow) -> Follow) = write { it.updating(instance, transform) }

    override suspend fun received(instance: String, event: FollowEvent?, history: Boolean, front: Front?): Boolean {
        var news = false
        write { list ->
            list.updating(instance) { follow ->
                val before = readHistory(instance)
                // A retry, or the relay and an app both sending: told already, and maybe overtaken since.
                val new = event?.takeIf { before.none(it::repeats) }
                // A switch no newer than one already told was held up, or that one has since been corrected
                // or deleted. A correction may well be older: deleting the latest goes back to the one before.
                val latest = new?.takeIf {
                    val newest = follow.newest(before)
                    SwitchAnnouncement.isCorrection(it.text) || newest == null || it.switchedAtInstant?.isAfter(newest) != false
                }
                news = event == null || latest != null
                val all = listOfNotNull(new) + before
                val next = follow.copy(
                    reached = follow.reached || event == null,
                    // One told late may be from before they changed it.
                    noHistory = if (news) !history else follow.noHistory,
                    lastText = latest?.text ?: follow.lastText,
                    lastSwitchedAt = latest?.switchedAt ?: follow.lastSwitchedAt,
                    newestAt = follow.newest(all)?.toString(),
                    front = if (latest != null) front else follow.front,
                )
                // The latest stays, to know it by if it's told again.
                val kept = if (!next.noHistory) all.take(MAX_HISTORY) else all.filter(next::shows).take(1)
                putString(historyKey(instance), json.encodeToString(historySerializer, kept))
                next
            }
        }
        return news
    }

    override suspend fun remove(instance: String) = write { list ->
        remove(historyKey(instance))
        list.filterNot { it.instance == instance }
    }

    // commit(), not apply(): already on IO, and the push service's process may
    // end as soon as its callback returns.
    private suspend fun write(change: SharedPreferences.Editor.(List<Follow>) -> List<Follow>) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val edit = prefs.edit()
            val next = edit.change(_follows.value)
            edit.putString(KEY_FOLLOWS, json.encodeToString(serializer, next)).commit()
            _follows.value = next
            historyWrites.update { it + 1 }
        }
    }

    private fun read(): List<Follow> = prefs.decode(KEY_FOLLOWS, serializer)

    private fun readHistory(instance: String): List<FollowEvent> = prefs.decode(historyKey(instance), historySerializer)

    private fun <T> SharedPreferences.decode(key: String, serializer: KSerializer<List<T>>): List<T> =
        getString(key, null)
            ?.let { runCatching { json.decodeFromString(serializer, it) }.getOrNull() }
            .orEmpty()

    companion object {
        private const val PREFS_FILE = "pluralware_following"
        private const val KEY_FOLLOWS = "follows"
        private const val MAX_HISTORY = 100
        private val json = Json { ignoreUnknownKeys = true }
        private val serializer = ListSerializer(Follow.serializer())
        private val historySerializer = ListSerializer(FollowEvent.serializer())

        private fun historyKey(instance: String) = "history_$instance"

        @Volatile private var instance: EncryptedFollowingStore? = null

        fun get(context: Context): EncryptedFollowingStore =
            instance ?: synchronized(this) {
                instance ?: EncryptedFollowingStore(EncryptedPrefs.open(context.applicationContext, PREFS_FILE)).also { instance = it }
            }
    }
}

private fun List<Follow>.updating(instance: String, transform: (Follow) -> Follow): List<Follow> =
    map { if (it.instance == instance) transform(it) else it }

private fun List<Follow>.upserting(follow: Follow): List<Follow> =
    if (any { it.instance == follow.instance }) updating(follow.instance) { follow } else this + follow
