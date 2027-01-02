package org.foggyden.pluralware.mobile.following

import android.content.Context
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.foggyden.pluralware.shared.notify.EncryptedFollowingStore
import org.foggyden.pluralware.shared.notify.Follow
import org.foggyden.pluralware.shared.notify.FollowEvent
import org.foggyden.pluralware.shared.notify.Front
import org.foggyden.pluralware.shared.notify.Fronter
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
    fun `the same switch told twice changes nothing, whatever came between`() = runBlocking {
        val told = listOf(
            event("Alex is fronting", 10, 1),
            // A fix of who was in that switch has the same time.
            event("Correction: Alex and Bea are fronting", 10, 2),
            event("Correction: Cam is fronting", 9, 3),
            event("Bea is fronting", 11, 4),
            // Another switch to the same member isn't a repeat.
            event("Alex is fronting", 12, 5),
        )
        following("a")
        for ((i, new) in told.withIndex()) {
            assertEquals("news: $new", true, store.received("a", new))
            val before = store.follows.value to texts("a")
            for (repeat in told.take(i + 1)) {
                assertEquals("not news: $repeat", false, store.received("a", repeat.copy(receivedAt = 99)))
                assertEquals("$repeat again, after $new", before, store.follows.value to texts("a"))
            }
        }
        assertEquals(told.reversed().map { it.text }, texts("a"))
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
            // From before the deleted one, so this was late too: a new switch is newer than both.
            event("Dani is fronting", 11, 5) to "Correction: Alex is fronting",
            event("Eli is fronting", 13, 6) to "Eli is fronting",
        )
        following("a")
        for ((event, latest) in cases) {
            store.received("a", event)
            assertEquals("after ${event.text}", latest, store.follows.value.single().lastText)
        }
        assertEquals("late ones are still kept", cases.size, texts("a").size)
    }

    @Test
    fun `with no history shared only what the card shows is kept, and the card is the same`() = runBlocking {
        following("on", "off")
        // Asked for after some were kept.
        for (id in listOf("on", "off")) store.received(id, event("Alex is fronting", 10, 1))
        val told = listOf(
            null,
            event("Bea is fronting", 12, 2),
            event("Cam is fronting", 11, 3),
            event("Bea is fronting", 12, 4),
            event("Correction: Dee is fronting", 12, 5),
            // The switch from before it was corrected, sent again.
            event("Bea is fronting", 12, 6),
            // That switch was deleted, then sent again.
            event("Correction: Eli is fronting", 9, 7),
            event("Gus is fronting", 12, 7),
            // A correction to a later time and back, around one held up between them.
            event("Correction: Hal is fronting", 13, 8),
            event("Correction: Ira is fronting", 9, 8),
            event("Gus is fronting", 12, 8),
            event("Jo is fronting", 13, 8),
            event("Switched out", 14, 8),
        )
        for (new in told) {
            assertEquals("news: $new", store.received("on", new), store.received("off", new, history = false))
            val (on, off) = store.follows.value
            assertEquals("after $new", on.lastText, off.lastText)
            assertEquals("after $new", listOf(off.lastText), texts("off"))
            assertEquals(true, off.noHistory)
        }
        assertEquals("Switched out", texts("off").single())

        store.received("off", event("Fay is fronting", 15, 9))
        assertEquals("shared again", listOf("Fay is fronting", "Switched out"), texts("off"))
        assertEquals(false, store.follows.value.last().noHistory)
    }

    @Test
    fun `a switch kept before this was known stays told once history isn't shared`() = runBlocking {
        following("a")
        store.received("a", event("Bea is fronting", 12, 1))
        store.received("a", event("Correction: Alex is fronting", 10, 2))
        store.update("a") { it.copy(newestAt = null) }

        store.received("a", null, history = false)
        assertEquals(false, store.received("a", event("Bea is fronting", 12, 3), history = false))

        assertEquals(listOf("Correction: Alex is fronting"), texts("a"))
    }

    @Test
    fun `a switch told late doesn't change whether history is kept`() = runBlocking {
        for (history in listOf(true, false)) {
            val id = "$history"
            following(id)
            store.received(id, event("Alex is fronting", 10, 1), !history)
            store.received(id, null, history)
            store.received(id, event("Bea is fronting", 9, 2), !history)
            store.received(id, event("Alex is fronting", 10, 3), !history)
            assertEquals(!history, store.follows.value.first { it.instance == id }.noHistory)
        }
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
        following("heard", "unheard", "moved")
        store.received("heard", event("Alex is fronting", 10, 1))
        store.update("moved") { it.registered("first").registered("second") }

        for (id in listOf("heard", "unheard", "moved")) {
            store.update(id) { it.unregistered() }
            assertEquals(FollowStep.Stopped, store.follows.value.first { it.instance == id }.step)
            store.update(id) { it.copy(problem = null, stopped = false) }
            assertEquals(FollowStep.Registering, store.follows.value.first { it.instance == id }.step)
            // Even the code it had before: they may have dropped it as dead.
            store.update(id) { it.registered("code-$id") }
        }

        assertEquals(listOf(FollowStep.CodeChanged, FollowStep.SendCode, FollowStep.CodeChanged), store.follows.value.map { it.step })
        assertEquals(listOf("Alex is fronting"), texts("heard"))
    }

    @Test
    fun `the faces shown are always those of the words shown`() = runBlocking {
        fun front(who: String) = Front(listOf(Fronter(who, pk = "abcde")), pk = "exmpl")
        val alex = event("Alex is fronting", 10, 1)
        val pushes = listOf(
            alex to front("Alex"),
            null to null,
            event("Bea is fronting", 12, 2) to front("Bea"),
            // Held up, and told again.
            event("Cam is fronting", 11, 3) to front("Cam"),
            alex to front("Alex"),
            event("Correction: Dee is fronting", 9, 4) to front("Dee"),
            // From a sender that shares only words.
            event("Eli is fronting", 13, 5) to null,
            event("Fay is fronting", 14, 6) to front("Fay"),
            event("Switched out", 15, 7) to null,
        )
        for (history in listOf(true, false)) {
            val id = "history-$history"
            following(id)
            val told = pushes.mapNotNull { (event, front) -> event?.let { it.text to front } }.toMap()
            for ((event, front) in pushes) {
                store.received(id, event, history, front)
                val follow = EncryptedFollowingStore(prefs).follows.value.single { it.instance == id }
                assertEquals("after ${event?.text}", told[follow.lastText], follow.front)
            }
            assertEquals("Switched out", store.follows.value.single { it.instance == id }.lastText)
        }
    }
}
