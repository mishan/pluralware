package org.foggyden.pluralware.mobile.following

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import java.time.Instant
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.foggyden.pluralware.shared.notify.EncryptedFollowingStore
import org.foggyden.pluralware.shared.notify.Follow
import org.foggyden.pluralware.shared.notify.FollowingStore
import org.foggyden.pluralware.shared.notify.Front
import org.foggyden.pluralware.shared.notify.Fronter
import org.foggyden.pluralware.shared.notify.SwitchPayload
import org.foggyden.pluralware.shared.preview.PreviewData
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.unifiedpush.android.connector.data.PushMessage

@RunWith(RobolectricTestRunner::class)
class FollowPushServiceTest {
    /** The service, over preferences that aren't encrypted: there's no Keystore here. */
    class TestService : FollowPushService() {
        override val store: FollowingStore by lazy {
            EncryptedFollowingStore(applicationContext.getSharedPreferences("follows", Context.MODE_PRIVATE))
        }
    }

    private val service = Robolectric.buildService(TestService::class.java).create().get()
    private val manager = RuntimeEnvironment.getApplication().getSystemService(NotificationManager::class.java)

    @Before
    fun follow() = runBlocking {
        service.store.upsert(Follow("a", "The Orchard", vapid = "v", myName = "Me", followCode = "code"))
    }

    private fun push(text: String, hour: Int, decrypted: Boolean = true) {
        val payload = SwitchPayload("The Orchard", text, "2026-01-15T%02d:00:00Z".format(hour))
        service.onMessage(PushMessage(payload.toBytes(), decrypted), "a")
    }

    private fun shown() = shadowOf(manager).allNotifications.map { it.extras.getCharSequence(Notification.EXTRA_TEXT).toString() }

    private fun history() = runBlocking { service.store.history("a").first().map { it.text } }

    @Test
    fun `the notification says what the card does, whatever order pushes come in`() {
        val pushes = listOf(
            "Alex is fronting" to 10, "Bea is fronting" to 12, "Alex is fronting" to 10, "Cam is fronting" to 11,
            "Correction: Cam is fronting" to 11, "Bea is fronting" to 12,
        )
        for ((text, hour) in pushes) {
            push(text, hour)
            assertEquals("after $text", listOf(service.store.follows.value.single().lastText), shown())
        }
        assertEquals("Correction: Cam is fronting", shown().single())
    }

    @Test
    fun `a test is notified beside the last switch, and leaves what they've told as it was`() {
        push("Alex is fronting", 10)
        val told = service.store.follows.value.single()

        val test = SwitchPayload.testMessage("The Orchard", Instant.parse("2026-01-15T11:00:00Z"))
        service.onMessage(PushMessage(test.toBytes(), true), "a")

        assertEquals(setOf("Alex is fronting", SwitchPayload.TEST_TEXT), shown().toSet())
        assertEquals(told.copy(reached = true), service.store.follows.value.single())
        assertEquals(listOf("Alex is fronting"), history())
    }

    @Test
    fun `who a switch names is kept, without an avatar on someone's own server`() {
        val sent = Fronter("Alex", pronouns = "he/him", avatar = "https://example.com/who-looked.png")
        val payload = SwitchPayload("The Orchard", "Alex is fronting", "2026-01-15T10:00:00Z", front = listOf(sent))
        service.onMessage(PushMessage(payload.toBytes(), true), "a")

        assertEquals(Front(listOf(sent.copy(avatar = null))), service.store.follows.value.single().front)
    }

    @Test
    fun `a switch or a test that says to keep no history deletes what was kept`() {
        fun deliver(payload: SwitchPayload) = service.onMessage(PushMessage(payload.copy(history = false).toBytes(), true), "a")
        push("Alex is fronting", 10)
        push("Bea is fronting", 11)

        deliver(SwitchPayload.testMessage("The Orchard", Instant.EPOCH))
        assertEquals(listOf("Bea is fronting"), history())

        deliver(SwitchPayload("The Orchard", "Cam is fronting", "2026-01-15T12:00:00Z"))
        assertEquals(listOf("Cam is fronting"), history())
    }

    @Test
    fun `a test before any switch shows they have the code, until the push app drops it`() {
        assertEquals(FollowStep.SendCode, service.store.follows.value.single().step)

        service.onMessage(PushMessage(SwitchPayload.testMessage("The Orchard", Instant.EPOCH).toBytes(), true), "a")
        assertEquals(FollowStep.Live, service.store.follows.value.single().step)

        service.onUnregistered("a")
        assertEquals("the next code must be sent", true, service.store.follows.value.single().codeChanged)
    }

    @Test
    fun `a switch fixed to someone, away and back again shows each fix, and a repeat of one changes nothing`() {
        val front = PreviewData.currentSwitch
        fun fix(who: Int) = SwitchPayload.correction(
            "The Orchard", front.copy(members = listOf(PreviewData.members[who])), PreviewData.members.map { it.uuid }.toSet(), Instant.EPOCH,
        )
        fun deliver(payload: SwitchPayload) = service.onMessage(PushMessage(payload.toBytes(), true), "a")
        // The first from an app too old to give it an id.
        val fixes = listOf(fix(1).copy(id = null), fix(0), fix(1))

        for ((i, new) in fixes.withIndex()) {
            deliver(new)
            // The push service sending any of them again.
            for (again in fixes.take(i + 1)) {
                deliver(again)
                assertEquals(new.text, service.store.follows.value.single().lastText)
            }
        }
        assertEquals(fixes.reversed().map { it.text }, history())
    }

    @Test
    fun `a push the connector couldn't decrypt is ignored`() {
        push("Alex is fronting", 10, decrypted = false)

        assertEquals(emptyList<String>(), shown())
        assertEquals(emptyList<String>(), history())
    }

    @Test
    fun `a dropped registration keeps the follow and what it told, and is notified once`() {
        push("Alex is fronting", 10)

        service.onUnregistered("a")
        assertEquals(FollowStep.Stopped, service.store.follows.value.single().step)
        assertEquals(listOf("Alex is fronting"), history())
        assertEquals("You've stopped hearing from The Orchard", titles().single())

        manager.cancelAll()
        service.onUnregistered("a")
        assertEquals("not again", emptyList<String>(), titles())
    }

    private fun titles() = shadowOf(manager).allNotifications.map { it.extras.getCharSequence(Notification.EXTRA_TITLE).toString() }
}
