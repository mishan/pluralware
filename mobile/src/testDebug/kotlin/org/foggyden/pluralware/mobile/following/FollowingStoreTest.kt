package org.foggyden.pluralware.mobile.following

import android.content.Context
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.foggyden.pluralware.shared.notify.EncryptedFollowingStore
import org.foggyden.pluralware.shared.notify.Follow
import org.foggyden.pluralware.shared.notify.FollowEvent
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** The real store, over preferences that aren't encrypted: there's no Keystore here. */
@RunWith(RobolectricTestRunner::class)
class FollowingStoreTest {
    private val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("follows", Context.MODE_PRIVATE)
    private val store = EncryptedFollowingStore(prefs)

    private fun event(text: String, hour: Int, receivedAt: Long) =
        FollowEvent(text, "2026-01-15T%02d:00:00Z".format(hour), receivedAt)

    private suspend fun following(vararg ids: String) =
        ids.forEach { store.upsert(Follow(it, "System $it", vapid = "v", myName = "Me", followCode = "code-$it")) }

    private suspend fun texts(id: String) = store.history(id).first().map { it.text }

    @Test
    fun `each system's switches are kept, newest first, and survive a restart`() = runBlocking {
        following("a", "b")
        val events = listOf(event("Alex is fronting", 10, 1), event("Bea is fronting", 11, 2))
        events.forEach { store.received("a", it) }
        store.received("b", event("Switched out", 9, 3))

        val restarted = EncryptedFollowingStore(prefs)
        assertEquals(events.reversed(), restarted.history("a").first())
        assertEquals(listOf("Switched out"), restarted.history("b").first().map { it.text })
        assertEquals("Bea is fronting", restarted.follows.value.first { it.instance == "a" }.lastText)
    }

    @Test
    fun `the same switch told twice is kept once, whatever came between`() = runBlocking {
        following("a")
        store.received("a", event("Alex is fronting", 10, 1))
        store.received("a", event("Bea is fronting", 11, 2))
        store.received("a", event("Alex is fronting", 10, 3))
        // Another switch to the same member isn't a repeat.
        store.received("a", event("Alex is fronting", 12, 4))

        assertEquals(listOf("Alex is fronting", "Bea is fronting", "Alex is fronting"), texts("a"))
    }

    @Test
    fun `the oldest go once there are a hundred`() = runBlocking {
        following("a")
        repeat(101) { store.received("a", event("Switch $it", 10, it.toLong())) }

        assertEquals((100 downTo 1).map { "Switch $it" }, texts("a"))
    }

    @Test
    fun `the latest shown never goes back in time, except for a correction`() = runBlocking {
        val cases = listOf(
            event("Alex is fronting", 10, 1) to "Alex is fronting",
            event("Bea is fronting", 12, 2) to "Bea is fronting",
            event("Cam is fronting", 11, 3) to "Bea is fronting",
            // The latest switch was deleted, so the front went back to one before it.
            event("Correction: Alex is fronting", 10, 4) to "Correction: Alex is fronting",
            event("Dani is fronting", 11, 5) to "Dani is fronting",
        )
        following("a")
        for ((event, latest) in cases) {
            store.received("a", event)
            assertEquals("after ${event.text}", latest, store.follows.value.single().lastText)
        }
        assertEquals("late ones are still kept", cases.size, texts("a").size)
    }

    @Test
    fun `unfollowing forgets the history, and nothing late brings it back`() = runBlocking {
        following("a", "b")
        store.received("a", event("Alex is fronting", 10, 1))
        store.received("b", event("Bea is fronting", 10, 1))

        store.remove("a")
        store.received("a", event("Cam is fronting", 11, 2))

        assertEquals(emptyList<String>(), texts("a"))
        assertEquals("nothing of it is left", false, prefs.all.toString().contains("Alex"))
        assertEquals(listOf("Bea is fronting"), texts("b"))
    }

    @Test
    fun `a dropped registration keeps the follow and its history, and needs a new code sent`() = runBlocking {
        following("heard", "unheard")
        store.received("heard", event("Alex is fronting", 10, 1))

        for (id in listOf("heard", "unheard")) {
            store.update(id) { it.unregistered() }
            assertEquals(FollowStep.Stopped, store.follows.value.first { it.instance == id }.step)
            store.update(id) { it.copy(problem = null, stopped = false) }
            assertEquals(FollowStep.Registering, store.follows.value.first { it.instance == id }.step)
            // Even the code it had before: they may have dropped it as dead.
            store.update(id) { it.registered("code-$id") }
        }

        assertEquals(listOf(FollowStep.CodeChanged, FollowStep.SendCode), store.follows.value.map { it.step })
        assertEquals(listOf("Alex is fronting"), texts("heard"))
    }
}
