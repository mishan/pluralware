package org.foggyden.pluralware.shared.notify

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.foggyden.pluralware.shared.model.Member
import org.foggyden.pluralware.shared.preview.PreviewData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SwitchAnnouncerTest {

    private val kit = Friend.Simple("s1", "Kit", "pw_kit")
    private val rue = Friend.Simple("s2", "Rue", "pw_rue")
    private val config = SharingConfig(friends = listOf(kit, rue), ntfy = NtfyServer("https://ntfy.example"))
    private val switch = PreviewData.currentSwitch
    private val sharer = mockk<SwitchSharer>()
    private val now = 1_000_000L

    @Test
    fun `records friends who have gone`() = runTest {
        val store = InMemorySharingStore(config)
        coEvery { sharer.announce(any(), any(), any()) } returns
            mapOf(kit to SendOutcome.Delivered, rue to SendOutcome.Gone)

        val changed = SwitchAnnouncer.announce(store, sharer, switch, now)

        assertTrue(changed)
        assertEquals(mapOf("s2" to now), store.goneFlow.value)
    }

    @Test
    fun `a gone friend who receives again is back`() = runTest {
        val store = InMemorySharingStore(config)
        val longAgo = now - GoneFriends.RETRY_AFTER_MILLIS
        store.markGone(setOf("s2"), longAgo)
        coEvery { sharer.announce(any(), any(), any()) } returns
            mapOf(kit to SendOutcome.Delivered, rue to SendOutcome.Delivered)

        val changed = SwitchAnnouncer.announce(store, sharer, switch, now)

        assertTrue(changed)
        assertTrue(store.goneFlow.value.isEmpty())
    }

    @Test
    fun `a Discord channel found gone stays skipped, past the day other friends get`() = runTest {
        val server = Friend.Discord("d1", "Server", "123456789012345678", "tok")
        val withDiscord = config.copy(friends = config.friends + server)
        coEvery { sharer.announce(any(), any(), any()) } returns emptyMap()
        val longAgo = now - 2 * GoneFriends.RETRY_AFTER_MILLIS
        for (foundBy in listOf("this device", "the other device")) {
            io.mockk.clearMocks(sharer, answers = false)
            val store = InMemorySharingStore(withDiscord)
            if (foundBy == "this device") store.markGone(setOf("d1", "s2"), longAgo) else store.setPeerGone(mapOf("d1" to longAgo, "s2" to longAgo))

            SwitchAnnouncer.announce(store, sharer, switch, now)

            coVerify { sharer.announce(withDiscord, switch, setOf("d1")) }
        }
    }

    @Test
    fun `each friend's last failure is kept until they're delivered to`() = runTest {
        val store = InMemorySharingStore(config)
        coEvery { sharer.announce(any(), any(), any()) } returns
            mapOf(kit to SendOutcome.Failed("HTTP 500"), rue to SendOutcome.Delivered)

        SwitchAnnouncer.announce(store, sharer, switch, now)
        assertEquals(mapOf("s1" to "HTTP 500"), store.failuresFlow.value)

        coEvery { sharer.announce(any(), any(), any()) } returns mapOf(kit to SendOutcome.Delivered)
        SwitchAnnouncer.announce(store, sharer, switch, now)
        assertEquals(emptyMap<String, String>(), store.failuresFlow.value)
    }

    @Test
    fun `a removed friend's last failure goes with them, even from a send that finished after`() = runTest {
        val store = InMemorySharingStore(config)
        coEvery { sharer.announce(any(), any(), any()) } returns mapOf(kit to SendOutcome.Failed("HTTP 500"))
        SwitchAnnouncer.announce(store, sharer, switch, now)

        store.set(config.copy(friends = listOf(rue)))
        assertEquals(emptyMap<String, String>(), store.failuresFlow.value)
        store.recordSends(mapOf("s1" to "HTTP 500"), emptySet())
        assertEquals(emptyMap<String, String>(), store.failuresFlow.value)
    }

    @Test
    fun `skips friends gone within the last day`() = runTest {
        val store = InMemorySharingStore(config)
        store.markGone(setOf("s2"), now - 1)
        coEvery { sharer.announce(any(), any(), any()) } returns mapOf(kit to SendOutcome.Delivered)

        val changed = SwitchAnnouncer.announce(store, sharer, switch, now)

        assertFalse(changed)
        coVerify { sharer.announce(config, switch, setOf("s2")) }
    }

    @Test
    fun `sends nothing while the relay sends`() = runTest {
        val relay = RelaySettings(url = "https://relay.example", adminSecret = "a", webhookPath = "w", enabled = true)
        val store = InMemorySharingStore(config.copy(relay = relay))

        val changed = SwitchAnnouncer.announce(store, sharer, switch, now)

        assertFalse(changed)
        coVerify(exactly = 0) { sharer.announce(any(), any(), any()) }
    }

    @Test
    fun `a correction goes out even while the relay sends, which tells friends only of new switches`() = runTest {
        val relay = RelaySettings(url = "https://relay.example", adminSecret = "a", webhookPath = "w", enabled = true)
        val store = InMemorySharingStore(config.copy(relay = relay))
        store.markGone(setOf("s2"), now - 1)
        coEvery { sharer.announceCorrection(any(), any(), any(), any()) } returns mapOf(kit to SendOutcome.Gone)

        val changed = SwitchAnnouncer.correct(store, sharer, before = switch, front = null, now = now)

        coVerify { sharer.announceCorrection(config.copy(relay = relay), null, setOf("s2"), any()) }
        assertTrue("its gone friends are recorded too", changed)
    }

    @Test
    fun `a correction waits for an announcement still being sent, so the mistake can't land last`() = runTest {
        val store = InMemorySharingStore(config)
        val announcing = kotlinx.coroutines.CompletableDeferred<Unit>()
        val order = mutableListOf<String>()
        coEvery { sharer.announce(any(), any(), any()) } coAnswers {
            announcing.await()
            order += "announced"
            emptyMap()
        }
        coEvery { sharer.announceCorrection(any(), any(), any(), any()) } coAnswers {
            order += "corrected"
            emptyMap()
        }

        val first = launch { SwitchAnnouncer.announce(store, sharer, switch, now) }
        testScheduler.runCurrent()
        val second = launch { SwitchAnnouncer.correct(store, sharer, null, switch, now) }
        testScheduler.runCurrent()
        announcing.complete(Unit)
        first.join()
        second.join()

        assertEquals(listOf("announced", "corrected"), order)
    }

    @Test
    fun `an announcement waiting its turn isn't sent if the relay took over meanwhile`() = runTest {
        val store = InMemorySharingStore(config)
        val correcting = kotlinx.coroutines.CompletableDeferred<Unit>()
        coEvery { sharer.announceCorrection(any(), any(), any(), any()) } coAnswers {
            correcting.await()
            emptyMap()
        }

        val first = launch { SwitchAnnouncer.correct(store, sharer, null, switch, now) }
        testScheduler.runCurrent()
        val second = launch { SwitchAnnouncer.announce(store, sharer, switch, now) }
        testScheduler.runCurrent()
        store.set(config.copy(relay = RelaySettings(url = "https://relay.example", adminSecret = "a", webhookPath = "w", enabled = true)))
        correcting.complete(Unit)
        first.join()
        second.join()

        coVerify(exactly = 0) { sharer.announce(any(), any(), any()) }
    }

    @Test
    fun `a correction friends couldn't tell from what they were told isn't sent`() = runTest {
        val m = PreviewData.members
        fun s(vararg members: Int) = org.foggyden.pluralware.shared.model.Switch("x", java.time.Instant.EPOCH, members.map { m[it] })
        val store = InMemorySharingStore(config.copy(sharedMemberUuids = setOf(m[0].uuid)))
        var sends = 0
        coEvery { sharer.announceCorrection(any(), any(), any(), any()) } answers {
            sends++
            emptyMap()
        }
        val cases = listOf(
            Triple("one hidden member for another", s(1), s(2)) to false,
            Triple("switched out either way", s(), null) to false,
            Triple("a named member joined by a hidden one", s(0), s(0, 1)) to true,
            Triple("what friends were told isn't known", null, s(1)) to true,
        )
        for ((case, sent) in cases) {
            val (what, before, after) = case
            sends = 0
            SwitchAnnouncer.correct(store, sharer, before, after, now)
            assertEquals(what, if (sent) 1 else 0, sends)
        }
    }

    @Test
    fun `a correction between members of the same name reaches only friends sent more than names`() = runTest {
        val m = PreviewData.members
        fun s(vararg members: Member) = org.foggyden.pluralware.shared.model.Switch("x", java.time.Instant.EPOCH, members.toList())
        val twin = m[1].copy(displayName = m[0].displayLabel)
        val code = FollowCode("Sam", "https://push.example/sam", "PUB", "AUTH")
        val friends = listOf(
            Friend.Private("faces", "Sam", code, details = true), Friend.Private("names", "Kit", code), Friend.Private("links", "Max", code, links = true),
            Friend.Simple("ntfy", "Lee", "pw_lee"),
        )
        val store = InMemorySharingStore(config.copy(friends = friends, sharedMemberUuids = setOf(m[0].uuid, twin.uuid)))
        val skipped = mutableListOf<Set<String>>()
        coEvery { sharer.announceCorrection(any(), any(), any(), any()) } answers {
            skipped += thirdArg<Set<String>>()
            emptyMap()
        }

        SwitchAnnouncer.correct(store, sharer, s(m[0]), s(twin), now)
        // Nobody may learn that who's hidden changed.
        SwitchAnnouncer.correct(store, sharer, s(m[0], m[2]), s(m[0], m[3]), now)
        SwitchAnnouncer.correct(store, sharer, s(m[0]), s(m[0], twin), now)

        assertEquals(listOf(setOf("names", "ntfy"), emptySet()), skipped)
    }

    @Test
    fun `skips friends the other device found gone within the last day`() = runTest {
        val store = InMemorySharingStore(config)
        store.setPeerGone(mapOf("s2" to now - 1))
        coEvery { sharer.announce(any(), any(), any()) } returns mapOf(kit to SendOutcome.Delivered)

        val changed = SwitchAnnouncer.announce(store, sharer, switch, now)

        coVerify { sharer.announce(config, switch, setOf("s2")) }
        // The other device's findings are never recorded as this one's.
        assertFalse(changed)
        assertTrue(store.goneFlow.value.isEmpty())
    }

    @Test
    fun `tries a friend the other device found gone over a day ago`() = runTest {
        val store = InMemorySharingStore(config)
        store.setPeerGone(mapOf("s2" to now - GoneFriends.RETRY_AFTER_MILLIS))
        val skipped = slot<Set<String>>()
        coEvery { sharer.announce(any(), any(), capture(skipped)) } returns
            mapOf(kit to SendOutcome.Delivered, rue to SendOutcome.Delivered)

        SwitchAnnouncer.announce(store, sharer, switch, now)

        assertEquals(emptySet<String>(), skipped.captured)
    }

    @Test
    fun `a friend found gone here again is a change to report`() = runTest {
        val store = InMemorySharingStore(config)
        store.markGone(setOf("s2"), now - GoneFriends.RETRY_AFTER_MILLIS)
        coEvery { sharer.announce(any(), any(), any()) } returns
            mapOf(kit to SendOutcome.Delivered, rue to SendOutcome.Gone)

        val changed = SwitchAnnouncer.announce(store, sharer, switch, now)

        assertTrue(changed)
        assertEquals(mapOf("s2" to now), store.goneFlow.value)
    }

    @Test
    fun `what was sent is kept for friends it reached, and goes when they do`() = runTest {
        val store = InMemorySharingStore(config)
        coEvery { sharer.announce(any(), any(), any()) } returns
            mapOf(kit to SendOutcome.Delivered, rue to SendOutcome.Failed("HTTP 500"))
        SwitchAnnouncer.announce(store, sharer, switch, now)
        val told = SwitchAnnouncement.text(switch, config.sharedMemberUuids)
        assertEquals(mapOf("s1" to LastSent(told, now)), store.lastSentFlow.value)

        coEvery { sharer.announceCorrection(any(), any(), any(), any()) } returns
            mapOf(kit to SendOutcome.Gone, rue to SendOutcome.Delivered)
        SwitchAnnouncer.correct(store, sharer, switch, null, now + 1)
        val corrected = SwitchAnnouncement.correction(null, config.sharedMemberUuids)
        assertEquals(mapOf("s1" to LastSent(told, now), "s2" to LastSent(corrected, now + 1)), store.lastSentFlow.value)

        store.set(config.copy(friends = listOf(rue)))
        assertEquals(setOf("s2"), store.lastSentFlow.value.keys)
        store.clear()
        assertEquals(emptyMap<String, LastSent>(), store.lastSentFlow.value)
    }

    @Test
    fun `a test clears a friend's marks if it arrives, marks them if they're gone, and is never kept`() = runTest {
        val cases = listOf(
            SendOutcome.Delivered to Marks(own = emptySet(), peer = emptySet(), failed = emptySet()),
            SendOutcome.Gone to Marks(own = setOf("s1"), peer = setOf("s1"), failed = setOf("s1")),
            SendOutcome.Failed("HTTP 418") to Marks(own = emptySet(), peer = setOf("s1"), failed = setOf("s1")),
        )
        for ((outcome, expected) in cases) {
            val store = InMemorySharingStore(config)
            if (outcome == SendOutcome.Delivered) store.markGone(setOf("s1"), 1)
            store.setPeerGone(mapOf("s1" to 1L))
            store.recordSends(mapOf("s1" to "HTTP 500"), emptySet())
            coEvery { sharer.test(any(), any(), any()) } returns outcome

            assertEquals(outcome, SwitchAnnouncer.test(store, sharer, "s1", now))

            val marks = Marks(store.goneFlow.value.keys, store.peerGoneFlow.value.keys, store.failuresFlow.value.keys)
            assertEquals("$outcome", expected, marks)
            val kept = if (outcome == SendOutcome.Delivered) null else "HTTP 500"
            assertEquals("a test's own failure isn't kept", kept, store.failuresFlow.value["s1"])
            assertEquals(emptyMap<String, LastSent>(), store.lastSentFlow.value)
        }
    }

    private data class Marks(val own: Set<String>, val peer: Set<String>, val failed: Set<String>)

    @Test
    fun `a test waits for a switch still being sent`() = runTest {
        val store = InMemorySharingStore(config)
        val announcing = kotlinx.coroutines.CompletableDeferred<Unit>()
        val order = mutableListOf<String>()
        coEvery { sharer.announce(any(), any(), any()) } coAnswers {
            announcing.await()
            order += "announced"
            emptyMap()
        }
        coEvery { sharer.test(any(), any(), any()) } coAnswers {
            order += "tested"
            SendOutcome.Delivered
        }

        val first = launch { SwitchAnnouncer.announce(store, sharer, switch, now) }
        testScheduler.runCurrent()
        val second = launch { SwitchAnnouncer.test(store, sharer, "s1", now) }
        testScheduler.runCurrent()
        announcing.complete(Unit)
        first.join()
        second.join()

        assertEquals(listOf("announced", "tested"), order)
    }

    @Test
    fun `testing someone who's no longer a friend sends nothing`() = runTest {
        assertEquals(null, SwitchAnnouncer.test(InMemorySharingStore(config), sharer, "nobody", now))
        coVerify(exactly = 0) { sharer.test(any(), any(), any()) }
    }
}
