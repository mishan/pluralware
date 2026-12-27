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
import org.foggyden.pluralware.shared.notify.SwitchPayload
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
    fun `a test before any switch shows they have the code, until the push app drops it`() {
        assertEquals(FollowStep.SendCode, service.store.follows.value.single().step)

        service.onMessage(PushMessage(SwitchPayload.testMessage("The Orchard", Instant.EPOCH).toBytes(), true), "a")
        assertEquals(FollowStep.Live, service.store.follows.value.single().step)

        service.onUnregistered("a")
        assertEquals("the next code must be sent", true, service.store.follows.value.single().codeChanged)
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
