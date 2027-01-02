package org.foggyden.pluralware.mobile.sharing

import android.content.Context
import io.mockk.mockk
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.foggyden.pluralware.shared.api.PluralKitToken
import org.foggyden.pluralware.shared.model.Member
import org.foggyden.pluralware.shared.model.SystemInfo
import org.foggyden.pluralware.shared.notify.DiscordWebhook
import org.foggyden.pluralware.shared.notify.FollowCode
import org.foggyden.pluralware.shared.notify.Friend
import org.foggyden.pluralware.shared.notify.InMemorySharingStore
import org.foggyden.pluralware.shared.notify.RelayClient
import org.foggyden.pluralware.shared.notify.RelaySettings
import org.foggyden.pluralware.shared.notify.SendOutcome
import org.foggyden.pluralware.shared.notify.SharingConfig
import org.foggyden.pluralware.shared.notify.VapidKeys
import org.foggyden.pluralware.shared.repository.InMemoryTokenStore
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SharingViewModelTest {

    private val relayServer = MockWebServer()

    /** Answers the relay's admin API by request, so tests needn't know its call order. */
    private val putStatuses = java.util.concurrent.LinkedBlockingQueue<Int>()
    private val deleteStatuses = java.util.concurrent.LinkedBlockingQueue<Int>()
    private val puts = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val deletes = java.util.concurrent.atomic.AtomicInteger()
    private val relayWrites = Mutex()

    private fun fakeRelay() = object : okhttp3.mockwebserver.Dispatcher() {
        override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse = when (request.method) {
            "GET" -> MockResponse().setBody("""{"configured":true,"enabled":false,"gone":[]}""")
            "PUT" -> {
                // Before recording it: a test that waits for this PUT and then
                // queues a status means that status for the next one.
                val status = putStatuses.poll() ?: 204
                puts += request.body.readUtf8()
                MockResponse().setResponseCode(status)
            }
            "DELETE" -> MockResponse().setResponseCode(deleteStatuses.poll() ?: 204).also { deletes.incrementAndGet() }
            else -> MockResponse().setResponseCode(404)
        }
    }
    private val system = SystemInfo("sys", "uuid-sys", "Sample", null)
    private val alex = Member("alex", "uuid-alex", "Alex", null, null, null, null)
    private val pushedToWatch = java.util.concurrent.CopyOnWriteArrayList<SharingConfig>()
    private lateinit var store: InMemorySharingStore

    @Before fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        relayServer.dispatcher = fakeRelay()
        relayServer.start()
        store = InMemorySharingStore(
            SharingConfig(
                sharedMemberUuids = setOf(alex.uuid),
                friends = listOf(Friend.Simple("s1", "Kit", "pw_kit")),
                relay = RelaySettings(
                    url = relayServer.url("/").toString(),
                    adminSecret = "admin-secret",
                    signingToken = "pk-token",
                ),
            ),
        )
    }

    private val created = mutableListOf<SharingViewModel>()

    @After fun tearDown() {
        // Stop each ViewModel's work and let any relay call in flight finish
        // before Main goes away; otherwise it resumes into the next test.
        val jobs = created.map { it.viewModelScope.coroutineContext.job.apply { cancel() } }
        relayServer.shutdown()
        runBlocking { withTimeout(5_000) { jobs.joinAll() } }
        Dispatchers.resetMain()
    }

    private val discordPosts = mutableListOf<Pair<DiscordWebhook.Address, String>>()
    private var discordAnswer: suspend () -> SendOutcome = { SendOutcome.Delivered }

    private var watchReachable = true
    private var testAnswer: suspend (String) -> SendOutcome? = { SendOutcome.Delivered }
    private var loads = 0

    private var membersLoad = true
    private val memberChanges = kotlinx.coroutines.flow.MutableSharedFlow<MemberChange>()
    private var watchGone = emptySet<String>()
    private var loading: suspend () -> Unit = {}

    private fun viewModel(membersLoad: Boolean = true) = SharingViewModel(
        tokenStore = InMemoryTokenStore(PluralKitToken("token")),
        sharingStore = store,
        appContext = mockk<Context>(relaxed = true),
        loadSystem = {
            loads++
            loading()
            if (membersLoad && this.membersLoad) system to listOf(alex) else error("offline")
        },
        relayClient = RelayClient.create("test"),
        pushToWatch = { if (watchReachable) pushedToWatch += it else error("no watch") },
        readWatchStatus = { watchGone },
        testFriend = { testAnswer(it) },
        relayWrites = relayWrites,
        memberChanges = memberChanges,
        testDiscord = { address, title -> discordPosts += address to title; discordAnswer() },
    ).also { created += it }

    /** The relay calls run on OkHttp's threads; wait for them in real time. */
    private fun eventually(what: String, check: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000
        while (!check()) {
            check(System.currentTimeMillis() < deadline) { "timed out waiting for: $what" }
            Thread.sleep(20)
        }
    }

    @Test
    fun `deleting from a relay waits for another relay write in flight`() {
        val relay = store.configFlow.value.relay!!
        // Each with what it leaves saved, so the next case doesn't start while it's still saving.
        val cases = listOf<Triple<String, (SharingViewModel) -> Unit, () -> Boolean>>(
            Triple("removing the relay", { it.removeRelay() }, { store.configFlow.value.relay == null }),
            Triple(
                "moving to another relay",
                { it.saveRelay("https://other.example", "s") },
                { store.configFlow.value.relay?.url == "https://other.example" },
            ),
            Triple(
                "retrying an unreachable one",
                { vm ->
                    runBlocking { store.addOrphan(relay.copy(url = relay.url + "old/")) }
                    vm.retryOrphans()
                },
                { store.orphanedRelays.value.isEmpty() },
            ),
        )
        for ((what, act, settled) in cases) {
            runBlocking { store.set(store.configFlow.value.copy(relay = relay)) }
            val vm = viewModel()
            eventually("initial sync") { vm.state.value.system != null && puts.isNotEmpty() }
            deletes.set(0)
            runBlocking { relayWrites.lock() }

            act(vm)
            Thread.sleep(200)
            assertEquals(what, 0, deletes.get())

            relayWrites.unlock()
            eventually("$what: the delete") { deletes.get() == 1 }
            eventually("$what: saved") { settled() }
        }
    }

    @Test
    fun `turning the relay on goes by the config once other relay writes are done`() {
        val vm = viewModel()
        eventually("initial sync") { puts.size == 1 }
        runBlocking { relayWrites.lock() }

        vm.setRelayEnabled(true)
        runBlocking { store.clear() }
        relayWrites.unlock()
        Thread.sleep(200)

        assertEquals(1, puts.size)
        assertEquals(SharingConfig(), store.configFlow.value)
    }

    @Test
    fun `turning the relay on waits for it, so a failed upload leaves the watch sending`() {
        val vm = viewModel()
        eventually("initial sync") { puts.size == 1 }
        putStatuses += 500

        vm.setRelayEnabled(true)
        eventually("the error") { vm.state.value.relayError != null }

        assertFalse(store.configFlow.value.relaySends)
        assertTrue(store.configFlow.value.appSends)
    }

    @Test
    fun `once the relay has it, sending moves off the watch`() {
        val vm = viewModel()
        eventually("initial sync") { puts.size == 1 }

        vm.setRelayEnabled(true)
        // The watch is told after the store is saved, so wait for that.
        eventually("the watch told") { pushedToWatch.lastOrNull()?.appSends == false }

        assertTrue(store.configFlow.value.relaySends)
        assertTrue(puts.last().contains("\"enabled\":true"))
    }

    @Test
    fun `without members loaded, nothing is uploaded and the screen says why`() {
        val vm = viewModel(membersLoad = false)

        vm.setRelayEnabled(true)
        eventually("the error") { vm.state.value.relayError != null }

        assertEquals(0, puts.size)
        assertFalse(store.configFlow.value.relaySends)
    }

    @Test
    fun `the watch never gets the relay's secrets`() {
        val vm = viewModel()
        eventually("initial sync") { puts.size == 1 }

        vm.setTitle("New title")
        eventually("pushed") { pushedToWatch.isNotEmpty() }

        val onWatch = pushedToWatch.last().relay
        assertNotNull(onWatch)
        assertEquals("", onWatch!!.adminSecret)
        assertNull(onWatch.signingToken)
        assertEquals("", onWatch.url)
    }

    @Test
    fun `an unreachable relay isn't forgotten until the user says so, and then it's remembered`() {
        val vm = viewModel()
        eventually("initial sync") { puts.size == 1 }
        val relay = store.configFlow.value.relay!!
        deleteStatuses += 503

        vm.removeRelay()
        eventually("the failure") { vm.state.value.relayRemoveFailed }
        assertNotNull(store.configFlow.value.relay)

        vm.removeRelayAnyway()
        eventually("removed") { store.configFlow.value.relay == null }
        assertEquals(listOf(relay), store.orphanedRelays.value)
    }

    private val webhook = "https://discord.com/api/webhooks/123456789012345678/tok_en"

    @Test
    fun `a Discord channel is added only once Discord takes its test post`() {
        val cases = listOf<Triple<suspend () -> SendOutcome, Boolean, String?>>(
            Triple({ SendOutcome.Delivered }, true, null),
            Triple({ SendOutcome.Gone }, false, "copied the whole link"),
            Triple({ SendOutcome.Failed("HTTP 400") }, false, "forum channel"),
            Triple({ SendOutcome.Failed("HTTP 429") }, false, "busy (HTTP 429)"),
            Triple({ SendOutcome.Failed("HTTP 403") }, false, "refused the test post (HTTP 403)"),
            Triple({ throw java.io.IOException("Couldn't reach Discord (UnknownHostException)") }, false, "Check your connection"),
        )
        for ((answer, added, says) in cases) {
            runBlocking { store.set(store.configFlow.value.copy(title = "Sample", friends = emptyList())) }
            discordPosts.clear()
            discordAnswer = answer
            val vm = viewModel()

            vm.addDiscordChannel(" $webhook ", "Server")

            assertEquals(listOf(DiscordWebhook.Address("123456789012345678", "tok_en") to "Sample"), discordPosts)
            val friends = store.configFlow.value.friends
            assertEquals(says, added, friends == listOf(Friend.Discord(friends.firstOrNull()?.id.orEmpty(), "Server", "123456789012345678", "tok_en")))
            assertEquals(says, added, vm.state.value.discordAdded)
            val error = vm.state.value.discordError
            if (says == null) assertNull(error) else assertTrue("$error", error!!.contains(says))
            assertFalse(vm.state.value.discordTesting)
        }
    }

    @Test
    fun `a link that isn't a Discord webhook, or a channel already added, is refused without posting`() {
        runBlocking {
            store.set(store.configFlow.value.copy(friends = listOf(Friend.Discord("d1", "Server", "123456789012345678", "tok_en"))))
        }
        val vm = viewModel()
        for ((link, says) in listOf(
            "https://discord.example/api/webhooks/123456789012345678/tok_en" to "isn't a Discord webhook link",
            webhook to "Remove it first",
        )) {
            vm.addDiscordChannel(link, "")

            assertFalse(vm.state.value.discordAdded)
            assertTrue(link, vm.state.value.discordError!!.contains(says))
        }
        assertEquals(emptyList<Any>(), discordPosts)
        assertEquals(1, store.configFlow.value.friends.size)
    }

    @Test
    fun `a second tap while the test post is out adds nothing more`() {
        runBlocking { store.set(store.configFlow.value.copy(friends = emptyList())) }
        val reply = kotlinx.coroutines.CompletableDeferred<SendOutcome>()
        discordAnswer = { reply.await() }
        val vm = viewModel()

        vm.addDiscordChannel(webhook, "Server")
        vm.addDiscordChannel(webhook, "Server")
        reply.complete(SendOutcome.Delivered)

        assertEquals(1, discordPosts.size)
        assertEquals(1, store.configFlow.value.friends.size)
    }

    private val follower = Friend.Private("p1", "Alex", FollowCode("Alex", "https://push.example/1", "p256dh", "auth"))
    private val newCode = FollowCode(
        "Al",
        "https://push.example/2",
        p256dh = "BP79_Pv6-fj39vX08_Lx8O_u7ezr6uno5-bl5OPi4eDf3t3c29rZ2NfW1dTT0tHQz87NzMvKycjHxsXEw8LBwL8",
        auth = "AAMGCQwPEhUYGx4hJCcqLQ",
    )

    private fun withFollower() = runBlocking {
        store.set(store.configFlow.value.copy(friends = listOf(follower, Friend.Simple("s1", "Kit", "pw_kit"))))
    }

    @Test
    fun `a new follow code keeps their name and place, under a new id that no mark applies to`() {
        withFollower()
        runBlocking {
            store.markGone(setOf("p1"), 1)
            store.setPeerGone(mapOf("p1" to 1L))
            store.recordSends(mapOf("p1" to "HTTP 500"), emptySet())
        }
        val vm = viewModel()

        assertTrue(vm.replaceFollowCode("p1", "here: ${newCode.encode()}"))

        val friends = store.configFlow.value.friends
        val replaced = friends.first() as Friend.Private
        assertEquals("Alex" to newCode, replaced.label to replaced.followCode)
        assertFalse(replaced.id == "p1")
        assertEquals(2, friends.size)
        eventually("the marks to go") { vm.gone.value.isEmpty() }
        assertEquals(emptyMap<String, String>(), vm.failures.value)
    }

    @Test
    fun `a new friend sees no history or details until they're turned on, and a new code keeps the choice`() {
        withFollower()
        runBlocking { store.set(store.configFlow.value.copy(vapid = VapidKeys("pub", "priv"))) }
        val vm = viewModel()
        fun history() = store.configFlow.value.friends.filterIsInstance<Friend.Private>().associate { it.label to it.history }
        fun details() = store.configFlow.value.friends.filterIsInstance<Friend.Private>().associate { it.label to it.details }

        assertTrue(vm.addFollowCode(newCode.encode(), "Bea"))
        assertEquals(mapOf("Alex" to true, "Bea" to false), history())
        assertEquals(mapOf("Alex" to false, "Bea" to false), details())

        val bea = store.configFlow.value.friends.last().id
        vm.setHistory(bea, true)
        vm.setHistory("p1", false)
        vm.setDetails("p1", true)
        assertTrue(vm.replaceFollowCode("p1", newCode.encode()))
        assertEquals(mapOf("Alex" to false, "Bea" to true), history())
        assertEquals(mapOf("Alex" to true, "Bea" to false), details())
    }

    @Test
    fun `turning links on for a friend keeps the system's ID to send, once it's known`() {
        withFollower()
        fun links() = store.configFlow.value.run { (friends.first() as Friend.Private).links to systemId }

        membersLoad = false
        val vm = viewModel()
        assertEquals(false to null, links())
        vm.setLinks("p1", true)
        assertEquals(true to null, links())

        membersLoad = true
        vm.load()
        assertEquals(true to "sys", links())
        vm.setLinks("p1", false)
        assertEquals(false to "sys", links())

        runBlocking { store.set(store.configFlow.value.copy(systemId = null)) }
        vm.setLinks("p1", true)
        assertEquals("already loaded", true to "sys", links())

        runBlocking { store.set(store.configFlow.value.copy(systemId = "old")) }
        vm.load()
        assertEquals("changed in PluralKit", true to "sys", links())
    }

    @Test
    fun `something that isn't a follow code changes nothing and says so`() {
        withFollower()
        val vm = viewModel()

        assertFalse(vm.replaceFollowCode("p1", "hello"))

        assertEquals(follower, store.configFlow.value.friends.first())
        assertEquals("That isn't a PluralWare follow code.", vm.state.value.followCodeError)
        vm.forgetFormState()
        assertNull(vm.state.value.followCodeError)
    }

    @Test
    fun `renaming keeps everything else, and a blank name is refused`() {
        withFollower()
        val vm = viewModel()

        vm.rename("p1", "  ")
        assertEquals(follower, store.configFlow.value.friends.first())

        vm.rename("p1", " Lee ")
        assertEquals(follower.copy(label = "Lee"), store.configFlow.value.friends.first())
    }

    @Test
    fun `a failed push to the watch is told until a retry gets through`() {
        watchReachable = false
        val vm = viewModel()

        vm.setTitle("New title")
        eventually("behind") { vm.state.value.watchBehind }

        watchReachable = true
        vm.retryWatch()

        eventually("caught up") { !vm.state.value.watchBehind }
        assertEquals("New title", pushedToWatch.last().title)
    }

    @Test
    fun `a test shows that it's going, then how it went, and a delivery clears what was reported`() {
        val reply = kotlinx.coroutines.CompletableDeferred<SendOutcome>()
        var asked = 0
        testAnswer = { asked++; reply.await() }
        val vm = viewModel()

        vm.sendTest("s1")
        vm.sendTest("s1")
        assertEquals(setOf("s1"), vm.state.value.testing)
        reply.complete(SendOutcome.Delivered)

        assertEquals(1, asked)
        assertEquals(emptySet<String>(), vm.state.value.testing)
        assertEquals(SendOutcome.Delivered, vm.state.value.testResults["s1"])
    }

    @Test
    fun `a delivered test to someone the watch or relay gave up on gives them a new id, so they're sent to again`() {
        for (reportedBy in listOf("the watch's status", "the watch's marks")) {
            runBlocking { store.set(store.configFlow.value.copy(friends = listOf(Friend.Simple("s1", "Kit", "pw_kit")))) }
            watchGone = if (reportedBy == "the watch's status") setOf("s1") else emptySet()
            if (watchGone.isEmpty()) runBlocking { store.setPeerGone(mapOf("s1" to 1L)) }
            val vm = viewModel()
            eventually("$reportedBy read") { "s1" in vm.gone.value }

            for (outcome in listOf(SendOutcome.Failed("HTTP 500"), SendOutcome.Delivered)) {
                testAnswer = { outcome }
                vm.sendTest("s1")
                eventually("the test") { vm.state.value.testing.isEmpty() }
                val friend = store.configFlow.value.friends.single()
                val back = outcome == SendOutcome.Delivered

                assertEquals("$reportedBy, $outcome", !back, friend.id == "s1")
                assertEquals("$reportedBy, $outcome", !back, friend.id in vm.gone.value)
                assertEquals("Kit", friend.label)
                assertEquals(outcome, vm.state.value.testResults[friend.id])
                if (back) assertEquals(friend.id, vm.state.value.newIds["s1"])
            }
        }
    }

    @Test
    fun `the relay never gets a name back that this app knows is old, whether a reload is out, fails, or read it`() {
        val sam = alex.copy(name = "Sam")
        val changes = listOf<Triple<String, MemberChange, Boolean>>(
            Triple("renamed here", { all -> all.map { if (it.uuid == sam.uuid) sam else it } }, true),
            Triple("deleted here", { all -> all.filterNot { it.uuid == alex.uuid } }, false),
            Triple("renamed elsewhere, seen by another fetch", { listOf(sam) }, true),
        )
        for ((what, change, named) in changes) for (works in listOf(false, true)) {
            val case = "$what, reload works: $works"
            puts.clear()
            loading = {}
            membersLoad = true
            val vm = viewModel()
            eventually("initial sync") { puts.size == 1 }
            assertTrue(case, "Alex" in puts.single())
            val hold = kotlinx.coroutines.CompletableDeferred<Unit>()
            loading = { hold.await() }
            membersLoad = works

            vm.opened()
            runBlocking { memberChanges.emit(change) }
            vm.removeFriend("nobody")
            eventually("$case: an edit made meanwhile isn't held up") { puts.size == 2 }
            hold.complete(Unit)
            eventually("$case: reloaded") { !vm.state.value.loading && puts.size == 3 }

            for (put in puts.drop(1)) assertTrue("$case: $put", "Alex" !in put && ("Sam" in put) == named)
        }
    }

    @Test
    fun `opening Settings again reloads and retries old relays, unless it's still loading`() {
        val vm = viewModel()
        eventually("initial sync") { puts.size == 1 }
        val before = loads
        runBlocking { store.addOrphan(store.configFlow.value.relay!!.copy(url = relayServer.url("/old/").toString())) }

        vm.opened()

        assertEquals(before + 1, loads)
        eventually("the old relay cleared") { store.orphanedRelays.value.isEmpty() }
    }
}
