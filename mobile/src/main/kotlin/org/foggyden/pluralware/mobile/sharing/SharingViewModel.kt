package org.foggyden.pluralware.mobile.sharing

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.foggyden.pluralware.mobile.BuildConfig
import org.foggyden.pluralware.shared.api.PluralKitClientFactory
import org.foggyden.pluralware.shared.api.PluralKitToken
import org.foggyden.pluralware.shared.handoff.SharingHandoff
import org.foggyden.pluralware.shared.model.Member
import org.foggyden.pluralware.shared.model.SystemInfo
import java.io.IOException
import org.foggyden.pluralware.shared.notify.DiscordSender
import org.foggyden.pluralware.shared.notify.DiscordWebhook
import org.foggyden.pluralware.shared.notify.FollowCode
import org.foggyden.pluralware.shared.notify.Friend
import org.foggyden.pluralware.shared.notify.Invite
import org.foggyden.pluralware.shared.notify.LastSent
import org.foggyden.pluralware.shared.notify.NtfyServer
import org.foggyden.pluralware.shared.notify.NtfyTopics
import org.foggyden.pluralware.shared.notify.NotifyHttp
import org.foggyden.pluralware.shared.notify.RelayClient
import org.foggyden.pluralware.shared.notify.RelayConfig
import org.foggyden.pluralware.shared.notify.RelaySettings
import org.foggyden.pluralware.shared.notify.SendOutcome
import org.foggyden.pluralware.shared.notify.SharingConfig
import org.foggyden.pluralware.shared.notify.SharingStore
import org.foggyden.pluralware.shared.notify.SwitchAnnouncer
import org.foggyden.pluralware.shared.notify.Vapid
import org.foggyden.pluralware.shared.repository.TokenStore
import kotlin.coroutines.cancellation.CancellationException

typealias MemberChange = (List<Member>) -> List<Member>

/**
 * The phone's side of sharing switches with friends
 * (docs/notifications-design.md). It owns the [SharingConfig]: every change
 * is saved here and pushed to the watch. Each app tells friends about the
 * switches it registers ([org.foggyden.pluralware.shared.notify.SwitchAnnouncer]).
 */
class SharingViewModel(
    private val tokenStore: TokenStore,
    private val sharingStore: SharingStore,
    private val appContext: Context,
    // Seams for tests; the defaults are the real things.
    private val loadSystem: suspend (PluralKitToken) -> Pair<SystemInfo, List<Member>> = ::loadFromPluralKit,
    private val relayClient: RelayClient = RelayClient.create(BuildConfig.VERSION_NAME),
    private val pushToWatch: suspend (SharingConfig) -> Unit = { SharingHandoff.push(appContext, it) },
    private val readWatchStatus: suspend () -> Set<String> = { SharingHandoff.readStatus(appContext) },
    /** Held for every write to the relay, by everything that writes to it. */
    private val relayWrites: Mutex = Mutex(),
    /** What this app learns of the system's members outside this screen, as changes to its list. */
    private val memberChanges: Flow<MemberChange> = emptyFlow(),
    /** A test message to one friend; null if they're no longer one. */
    private val testFriend: suspend (String) -> SendOutcome? = { null },
    private val testDiscord: suspend (DiscordWebhook.Address, String) -> SendOutcome = { address, title ->
        DiscordSender(NotifyHttp.create(BuildConfig.VERSION_NAME)).test(address, title)
    },
) : ViewModel() {

    data class State(
        val loading: Boolean = true,
        val loadError: String? = null,
        val system: SystemInfo? = null,
        val members: List<Member> = emptyList(),
        /** Friends the watch or the relay reported no longer subscribed; see [gone]. */
        val reportedGone: Set<String> = emptySet(),
        /** The watch didn't get the last change. */
        val watchBehind: Boolean = false,
        /** Friends a test message is on its way to. */
        val testing: Set<String> = emptySet(),
        /** How each friend's last test from this screen went. */
        val testResults: Map<String, SendOutcome> = emptyMap(),
        /** Friends' new ids by the ones a test found them under, for a screen opened on the old one. */
        val newIds: Map<String, String> = emptyMap(),
        val followCodeError: String? = null,
        /** Set after adding a Simple-mode friend, so the screen can show what to send them. */
        val newTopicUrl: String? = null,
        /** The relay's last complaint, or null when the last upload worked. */
        val relayError: String? = null,
        /** Whether the relay holds our config (it answers PluralKit's checks once it does). */
        val relayConfigured: Boolean = false,
        /** Removing the relay couldn't reach it; the screen offers "Remove anyway". */
        val relayRemoveFailed: Boolean = false,
        val ntfyError: String? = null,
        val discordError: String? = null,
        /** A Discord channel's test post is out; adding waits for Discord's answer. */
        val discordTesting: Boolean = false,
        /** A Discord channel was just added. */
        val discordAdded: Boolean = false,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    val config: StateFlow<SharingConfig> = sharingStore.configFlow

    /** Each friend's last failed send from this phone, by friend id. */
    val failures: StateFlow<Map<String, String>> = sharingStore.failuresFlow

    /** What each friend was last sent from this phone, by friend id. */
    val lastSent: StateFlow<Map<String, LastSent>> = sharingStore.lastSentFlow

    /** Friends this phone, the watch or the relay found no longer subscribed. */
    val gone: StateFlow<Set<String>> =
        combine(_state, sharingStore.goneFlow, sharingStore.peerGoneFlow) { state, own, peer ->
            state.reportedGone + own.keys + peer.keys
        }.stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    /** Relays let go of while unreachable; see [SharingStore.orphanedRelays]. */
    val orphanedRelays: StateFlow<List<RelaySettings>> = sharingStore.orphanedRelays

    private val changesWhileLoading = mutableListOf<MemberChange>()

    // Local edits run one at a time, each reading the config the previous one
    // saved. Relay uploads run one at a time on their own lock, each sending
    // the config as it is when its turn comes, so an older upload can never
    // land after a newer one, and no edit waits on the network.
    private val editLock = Mutex()

    init {
        load()
        retryOrphans()
        // Kept up with even when a reload fails: RelayNameSync gives the relay each new name, and an
        // upload from here mustn't put the old one back.
        memberChanges.onEach { change ->
            changesWhileLoading += change
            _state.update { it.copy(members = change(it.members)) }
        }.launchIn(viewModelScope)
    }

    fun load() {
        _state.update { it.copy(loading = true, loadError = null) }
        changesWhileLoading.clear()
        viewModelScope.launch {
            val token = tokenStore.getToken() ?: run {
                _state.update { it.copy(loading = false, loadError = "Connect your PluralKit account first.") }
                return@launch
            }
            try {
                val (system, members) = loadSystem(token)
                _state.update {
                    it.copy(loading = false, system = system, members = changesWhileLoading.fold(members) { all, change -> change(all) })
                }
                // Turned on while this couldn't load, or changed since: PluralKit lets some systems pick a new one.
                editLock.withLock {
                    val now = config.value
                    if (now.systemId != system.id && now.friends.any { it is Friend.Private && it.links }) save(now.copy(systemId = system.id))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(loading = false, loadError = e.message ?: "Couldn't load your members.") }
            }
            val watchGone = runCatching { readWatchStatus() }.getOrDefault(emptySet())
            val relayStatus = config.value.relay?.let { relay ->
                runCatching { relayClient.status(relay) }.getOrNull()
            }
            _state.update {
                it.copy(reportedGone = watchGone + relayStatus?.gone.orEmpty(), relayConfigured = relayStatus?.configured == true)
            }
            // Members are loaded now, so the relay's name list can be complete.
            requestRelaySync()
        }
    }

    /** Settings was opened again: what it shows may be out of date. */
    fun opened() {
        if (_state.value.loading) return
        load()
        retryOrphans()
    }

    /** A form opened afresh shows nothing left over from the last time. */
    fun forgetFormState() = _state.update {
        it.copy(
            followCodeError = null, ntfyError = null, discordError = null, newTopicUrl = null, discordAdded = false,
            relayRemoveFailed = false,
        )
    }

    fun forgetTest(id: String) = _state.update { it.copy(testResults = it.testResults - id) }

    fun sendTest(id: String) {
        if (id in _state.value.testing) return
        _state.update { it.copy(testing = it.testing + id, testResults = it.testResults - id) }
        val reported = id in _state.value.reportedGone || id in sharingStore.peerGoneFlow.value
        viewModelScope.launch {
            val outcome = try {
                testFriend(id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                SendOutcome.Failed(e.message ?: e.javaClass.simpleName)
            }
            // The watch or the relay would go on skipping them: it's under this id that they're marked gone.
            val now = if (reported && outcome == SendOutcome.Delivered) Friend.newId() else id
            if (now != id) {
                _state.update { it.copy(newIds = it.newIds.mapValues { (_, last) -> if (last == id) now else last } + (id to now)) }
                editLock.withLock {
                    save(config.value.run { copy(friends = friends.map { if (it.id == id) it.withId(now) else it }) })
                }
            }
            _state.update {
                it.copy(testing = it.testing - id, testResults = if (outcome == null) it.testResults else it.testResults + (now to outcome))
            }
        }
    }

    fun rename(id: String, label: String) {
        val name = label.trim().ifEmpty { return }
        change { config ->
            config.copy(
                friends = config.friends.map { friend ->
                    when {
                        friend.id != id -> friend
                        friend is Friend.Private -> friend.copy(label = name)
                        friend is Friend.Simple -> friend.copy(label = name)
                        else -> (friend as Friend.Discord).copy(label = name)
                    }
                },
            )
        }
    }

    /**
     * A Private friend's new follow code. It takes a new id too: that drops
     * every "gone" mark, here, on the watch and at the relay, which would
     * otherwise go on skipping them. Returns whether it worked.
     */
    fun replaceFollowCode(id: String, text: String): Boolean {
        val code = parseFollowCode(text) ?: return false
        change { config ->
            config.copy(
                friends = config.friends.map {
                    if (it.id == id && it is Friend.Private) it.copy(id = Friend.newId(), followCode = code) else it
                },
            )
        }
        return true
    }

    fun setHistory(id: String, on: Boolean) = change { config ->
        config.copy(friends = config.friends.map { if (it.id == id && it is Friend.Private) it.copy(history = on) else it })
    }

    fun setDetails(id: String, on: Boolean) = change { config ->
        config.copy(friends = config.friends.map { if (it.id == id && it is Friend.Private) it.copy(details = on) else it })
    }

    fun setLinks(id: String, on: Boolean) = change { config ->
        config.copy(
            friends = config.friends.map { if (it.id == id && it is Friend.Private) it.copy(links = on) else it },
            systemId = _state.value.system?.id ?: config.systemId,
        )
    }

    fun retryWatch() {
        viewModelScope.launch { editLock.withLock { pushWatch(config.value) } }
    }

    fun toggleMember(uuid: String) = change { config ->
        val shared = config.sharedMemberUuids
        config.copy(sharedMemberUuids = if (uuid in shared) shared - uuid else shared + uuid)
    }

    fun setTitle(title: String) = change { it.copy(title = title.trim().ifEmpty { SharingConfig.DEFAULT_TITLE }) }

    /** The invite link to send a friend for Private mode; makes this system's VAPID key the first time. */
    fun invite(onReady: (String) -> Unit) {
        viewModelScope.launch {
            val withKey = editLock.withLock {
                val current = config.value
                if (current.vapid != null) current else current.copy(vapid = Vapid.generate()).also { save(it) }
            }
            onReady(Invite(system = withKey.title, vapid = withKey.vapid!!.publicKey).link())
        }
    }

    /** Adds a Private-mode friend from the follow code they sent back. Returns whether it worked. */
    fun addFollowCode(text: String, label: String): Boolean {
        val code = parseFollowCode(text) ?: return false
        if (config.value.vapid == null) {
            _state.update { it.copy(followCodeError = "Send them an invite first; the follow code answers it.") }
            return false
        }
        _state.update { it.copy(followCodeError = null) }
        val friend = Friend.Private(
            id = Friend.newId(),
            label = label.trim().ifEmpty { code.name },
            followCode = code,
            history = false,
        )
        change { it.copy(friends = it.friends + friend) }
        return true
    }

    private fun parseFollowCode(text: String): FollowCode? {
        val code = FollowCode.parse(text)
        _state.update { it.copy(followCodeError = if (code == null) "That isn't a PluralWare follow code." else null) }
        return code
    }

    fun setNtfyServer(baseUrl: String, accessToken: String) {
        val url = baseUrl.trim()
        if (url.isNotEmpty() && !FollowCode.isPushEndpoint(url)) {
            _state.update { it.copy(ntfyError = "Use the server's https address.") }
            return
        }
        _state.update { it.copy(ntfyError = null) }
        change { it.copy(ntfy = if (url.isEmpty()) null else NtfyServer(url, accessToken.trim().ifEmpty { null })) }
    }

    fun addSimpleFriend(label: String) {
        val server = config.value.ntfy ?: return
        val topic = NtfyTopics.generate()
        val friend = Friend.Simple(id = Friend.newId(), label = label.trim().ifEmpty { "Friend" }, topic = topic)
        change { it.copy(friends = it.friends + friend) }
        _state.update { it.copy(newTopicUrl = NtfyTopics.url(server, topic)) }
    }

    /**
     * Adds a Discord channel from its webhook link (§15), once a test post
     * shows Discord takes it: a mistyped link, a deleted webhook or a forum
     * channel fails now rather than on a switch. [State.discordAdded] says it's saved.
     */
    fun addDiscordChannel(url: String, label: String) {
        if (_state.value.discordTesting) return
        val address = DiscordWebhook.parse(url)
        val error = when {
            address == null -> "That isn't a Discord webhook link. In Discord, open the channel's settings, " +
                "then Integrations, Webhooks, and Copy Webhook URL."
            config.value.friends.any { it is Friend.Discord && it.webhookId == address.id && it.webhookToken == address.token } ->
                "That channel is already added. Remove it first to add it again."
            else -> null
        }
        if (error != null || address == null) {
            _state.update { it.copy(discordError = error) }
            return
        }
        _state.update { it.copy(discordError = null, discordTesting = true, discordAdded = false) }
        viewModelScope.launch {
            val problem = try {
                when (val outcome = testDiscord(address, config.value.title)) {
                    SendOutcome.Delivered -> null
                    // A 401 here is as likely a link cut short as a reset token.
                    SendOutcome.Gone -> "Discord doesn't know this webhook. Check you copied the whole link, " +
                        "or make a new one if it was deleted."
                    is SendOutcome.Failed -> when (outcome.reason) {
                        "HTTP 400" -> "Discord refused the test post. A forum channel's webhook can't be used; pick a text channel."
                        "HTTP 429", "HTTP 500", "HTTP 502", "HTTP 503", "HTTP 504" ->
                            "Discord is busy (${outcome.reason}). Try again shortly."
                        else -> "Discord refused the test post (${outcome.reason})."
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                // DiscordSender's own message, which never names the webhook.
                "${e.message ?: "Couldn't reach Discord"}. Check your connection and try again."
            } catch (e: Exception) {
                "Couldn't post the test message (${e.javaClass.simpleName})."
            }
            _state.update { it.copy(discordError = problem, discordTesting = false) }
            if (problem != null) return@launch
            val friend = Friend.Discord(
                id = Friend.newId(),
                label = label.trim().ifEmpty { "Discord channel" },
                webhookId = address.id,
                webhookToken = address.token,
            )
            editLock.withLock { save(config.value.copy(friends = config.value.friends + friend)) }
            _state.update { it.copy(discordAdded = true) }
        }
    }

    fun dismissNewTopic() = _state.update { it.copy(newTopicUrl = null) }

    fun removeFriend(id: String) = change { config -> config.copy(friends = config.friends.filterNot { it.id == id }) }

    /**
     * Points sharing at a relay the user deployed (docs/notifications-design.md §10).
     * A different address is a different relay: the old one is told to forget
     * us, and the new one starts unconfirmed, with a fresh webhook path.
     */
    fun saveRelay(url: String, adminSecret: String) = relayEdit {
        val trimmedUrl = url.trim().trimEnd('/')
        val secret = adminSecret.trim()
        val old = config.value.relay
        val next = if (old != null && old.url == trimmedUrl) {
            old.copy(adminSecret = secret)
        } else {
            old?.let { letGo(it) }
            _state.update { it.copy(relayError = null, relayConfigured = false, relayRemoveFailed = false) }
            RelaySettings(url = trimmedUrl, adminSecret = secret)
        }
        save(config.value.copy(relay = next))
    }

    /** The token PluralKit showed for the webhook; uploading it lets the relay pass PluralKit's check. */
    fun setSigningToken(token: String) = change { config ->
        config.copy(relay = config.relay?.copy(signingToken = token.trim().ifEmpty { null }))
    }

    /**
     * Hands sending to the relay, or back to the apps. Turning it on waits
     * for the relay to accept the change, and only then tells the apps to
     * stop; otherwise nobody would send. Turning it off tells them first,
     * for the same reason.
     */
    fun setRelayEnabled(enabled: Boolean) = relayEdit {
        val relay = config.value.relay ?: return@relayEdit
        val next = config.value.copy(relay = relay.copy(enabled = enabled))
        if (!enabled) {
            save(next)
        } else if (uploadNow(next)) {
            saveLocally(next)
        }
    }

    /** Deletes our settings from the relay, then forgets it. If it can't be reached, asks first. */
    fun removeRelay() = relayEdit {
        val relay = config.value.relay ?: return@relayEdit
        try {
            relayClient.clear(relay)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.update {
                it.copy(
                    relayRemoveFailed = true,
                    relayError = "Couldn't reach the relay to delete your settings from it, so it " +
                        "still has them and may keep sending.",
                )
            }
            return@relayEdit
        }
        save(config.value.copy(relay = null))
        _state.update { it.copy(relayError = null, relayConfigured = false, relayRemoveFailed = false) }
    }

    /** Stops using an unreachable relay, remembering it to delete from later ([orphanedRelays]). */
    fun removeRelayAnyway() {
        viewModelScope.launch {
            editLock.withLock {
                val relay = config.value.relay ?: return@withLock
                sharingStore.addOrphan(relay)
                save(config.value.copy(relay = null))
                _state.update { it.copy(relayError = null, relayConfigured = false, relayRemoveFailed = false) }
            }
        }
    }

    /** Tries again to delete our settings from relays let go of while unreachable. */
    fun retryOrphans() {
        viewModelScope.launch {
            for (relay in sharingStore.orphanedRelays.value) {
                relayWrites.withLock {
                    if (runCatching { relayClient.clear(relay) }.isSuccess) sharingStore.removeOrphan(relay)
                }
            }
        }
    }

    /** Stops trying to reach a relay the user has dealt with themselves (e.g. deleted it). */
    fun forgetOrphan(relay: RelaySettings) {
        viewModelScope.launch { sharingStore.removeOrphan(relay) }
    }

    fun retryRelay() = if (_state.value.system == null) load() else requestRelaySync()

    private fun change(transform: (SharingConfig) -> SharingConfig) {
        viewModelScope.launch { editLock.withLock { save(transform(config.value)) } }
    }

    /** An edit that writes to the relay itself, reading the config only once no other relay write is under way. */
    private fun relayEdit(block: suspend () -> Unit) {
        viewModelScope.launch { editLock.withLock { relayWrites.withLock { block() } } }
    }

    /** Saves locally and on the watch, then brings the relay up to date in the background. */
    private suspend fun save(next: SharingConfig) {
        saveLocally(next)
        requestRelaySync()
    }

    private suspend fun saveLocally(next: SharingConfig) {
        sharingStore.set(next)
        pushWatch(next)
    }

    private suspend fun pushWatch(config: SharingConfig) {
        // Best-effort: with no watch in reach, the Data Layer delivers it later.
        // The watch gets no relay secrets (forWatch).
        val pushed = runCatching { pushToWatch(config.forWatch()) }
        _state.update { it.copy(watchBehind = pushed.isFailure) }
    }

    /** Asks the relay to forget us; if it can't be reached, remembers it for later. */
    private suspend fun letGo(relay: RelaySettings) {
        if (runCatching { relayClient.clear(relay) }.isFailure) sharingStore.addOrphan(relay)
    }

    private fun requestRelaySync() {
        viewModelScope.launch { relayWrites.withLock { uploadNow(config.value) } }
    }

    /**
     * Uploads [config] to its relay; true if the relay has it. Says why not,
     * rather than skipping quietly: an upload before the members load would
     * tell the relay to name nobody, so that waits, visibly.
     */
    private suspend fun uploadNow(config: SharingConfig): Boolean {
        val relay = config.relay ?: return false
        if (relay.signingToken == null) return false
        if (_state.value.system == null) {
            _state.update {
                it.copy(relayError = "Your members haven't loaded, so the relay can't be updated yet. Retry once they have.")
            }
            return false
        }
        val upload = RelayConfig.from(config, _state.value.members) ?: return false
        return try {
            relayClient.upload(relay, upload)
            _state.update { it.copy(relayError = null, relayConfigured = true) }
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.update {
                it.copy(relayError = (e.message ?: "Couldn't reach the relay.") + " It doesn't have your latest changes.")
            }
            false
        }
    }

    private companion object {
        suspend fun loadFromPluralKit(token: PluralKitToken): Pair<SystemInfo, List<Member>> {
            val client = PluralKitClientFactory.create(
                token = token,
                appVersion = BuildConfig.VERSION_NAME,
                enableLogging = BuildConfig.DEBUG,
            )
            return client.getOwnSystem() to client.getOwnMembers().sortedBy { it.displayLabel.lowercase() }
        }
    }

    class Factory(
        private val tokenStore: TokenStore,
        private val sharingStore: SharingStore,
        private val appContext: Context,
        private val relayWrites: Mutex,
        private val announcer: SwitchAnnouncer,
        private val memberChanges: Flow<MemberChange>,
    ) : androidx.lifecycle.ViewModelProvider.Factory by viewModelFactory({
        initializer {
            SharingViewModel(
                tokenStore,
                sharingStore,
                appContext,
                relayWrites = relayWrites,
                memberChanges = memberChanges,
                testFriend = { announcer.test(appContext, it) },
            )
        }
    })
}
