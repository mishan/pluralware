package org.foggyden.pluralware.shared.notify

import java.security.GeneralSecurityException
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.foggyden.pluralware.shared.model.Member
import org.foggyden.pluralware.shared.model.Switch

/**
 * Tells every friend about a switch, each in their own mode, in parallel
 * (docs/notifications-design.md §7). Never throws: every friend gets an
 * outcome, and the caller records the [SendOutcome.Gone] ones.
 */
class SwitchSharer(
    private val webPush: WebPushSender,
    private val ntfy: NtfySender,
    private val discord: DiscordSender,
) {
    suspend fun announce(
        config: SharingConfig,
        switch: Switch,
        skipFriendIds: Set<String> = emptySet(),
    ): Map<Friend, SendOutcome> =
        sendAll(config, SwitchPayload.of(config.title, switch, config.sharedMemberUuids), switch.members, skipFriendIds)

    /** [front] is who's fronting after a fix changed it; null if no switch is left. */
    suspend fun announceCorrection(
        config: SharingConfig,
        front: Switch?,
        skipFriendIds: Set<String> = emptySet(),
        now: Instant = Instant.now(),
    ): Map<Friend, SendOutcome> =
        sendAll(config, SwitchPayload.correction(config.title, front, config.sharedMemberUuids, now), front?.members.orEmpty(), skipFriendIds)

    suspend fun test(config: SharingConfig, friend: Friend, now: Instant): SendOutcome =
        sendTo(friend, config, SwitchPayload.testMessage(config.title, now), fronters = null)

    private suspend fun sendAll(
        config: SharingConfig,
        payload: SwitchPayload,
        fronters: List<Member>,
        skipFriendIds: Set<String>,
    ): Map<Friend, SendOutcome> = coroutineScope {
        config.friends
            .filter { it.id !in skipFriendIds }
            .map { friend -> async { friend to sendTo(friend, config, payload, fronters) } }
            .awaitAll()
            .toMap()
    }

    private suspend fun sendTo(friend: Friend, config: SharingConfig, payload: SwitchPayload, fronters: List<Member>?): SendOutcome =
        try {
            when (friend) {
                is Friend.Private -> {
                    val vapid = config.vapid ?: return SendOutcome.Failed("no VAPID key")
                    val theirs = payload.copy(history = friend.history)
                    withOneRetry { webPush.send(friend, vapid, fronters?.let { theirs.detailed(friend, it, config) } ?: theirs) }
                }
                is Friend.Simple -> {
                    val server = config.ntfy ?: return SendOutcome.Failed("no ntfy server")
                    withOneRetry { ntfy.send(server, friend.topic, payload.system, payload.text) }
                }
                is Friend.Discord -> withOneRetry { discord.send(friend, payload.system, payload.text) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: GeneralSecurityException) {
            SendOutcome.Failed("encryption: ${e.message}")
        } catch (e: Exception) {
            // Anything else about one friend (a malformed follow code, an
            // endpoint OkHttp or URI rejects) fails that friend alone; it must
            // never take the others, or the app, down with it.
            SendOutcome.Failed(e.message ?: e.javaClass.simpleName)
        }

    companion object {
        /** A sharer over one HTTP client carrying the app's User-Agent. */
        fun create(appVersion: String): SwitchSharer {
            val http = NotifyHttp.create(appVersion)
            return SwitchSharer(WebPushSender(http), NtfySender(http), DiscordSender(http))
        }
    }
}
