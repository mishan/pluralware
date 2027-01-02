package org.foggyden.pluralware.mobile.following

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import org.foggyden.pluralware.mobile.ui.LocalClock
import org.foggyden.pluralware.mobile.ui.theme.PluralWareTheme
import org.foggyden.pluralware.shared.notify.Follow
import org.foggyden.pluralware.shared.notify.FollowEvent
import org.foggyden.pluralware.shared.notify.Front
import org.foggyden.pluralware.shared.notify.Fronter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class FollowScreensTest {
    @get:Rule val compose = createComposeRule()

    private val events = mutableListOf<String>()
    private val now = Instant.parse("2026-01-15T12:00:00Z")

    private fun followed(follow: Follow, history: List<FollowEvent> = emptyList()) = compose.setContent {
        CompositionLocalProvider(
            LocalClock provides Clock.fixed(now, ZoneOffset.UTC),
            LocalUriHandler provides object : UriHandler { override fun openUri(uri: String) { events += uri } },
        ) {
            PluralWareTheme {
                FollowedContent(
                    follow, history,
                    onBack = { events += "back" },
                    onSendCode = { events += "send" },
                    onRetry = { events += "retry" },
                    onUnfollow = { events += "unfollow" },
                )
            }
        }
    }

    private val live = Follow(
        "a", "The Orchard", vapid = "v", myName = "Me", followCode = "code",
        lastText = "Wren is fronting", lastSwitchedAt = "2026-01-15T09:00:00Z",
    )

    @Test
    fun `their switches are listed under the day each arrived`() {
        fun at(iso: String) = Instant.parse(iso).toEpochMilli()
        followed(
            live,
            listOf(
                FollowEvent("Ash is fronting", "2026-01-15T09:00:00Z", at("2026-01-15T09:00:05Z")),
                // Switched before midnight, delivered after.
                FollowEvent("Kit is fronting", "2026-01-14T23:50:00Z", at("2026-01-15T00:10:00Z")),
                FollowEvent("Switched out", "2026-01-14T08:00:00Z", at("2026-01-14T08:00:05Z")),
                FollowEvent("Lee is fronting", "2026-01-10T08:30:00Z", at("2026-01-10T08:30:05Z")),
            ),
        )

        val tops = listOf(
            "Wren is fronting", "Today", "Ash is fronting", "Kit is fronting", "Yesterday", "Switched out", "Jan 10, 2026",
            "Lee is fronting",
        ).map { compose.onNodeWithText(it).assertIsDisplayed().fetchSemanticsNode().positionInRoot.y }
        assertEquals("in this order", tops.sorted(), tops)
        compose.onNodeWithText("Jan 14, 2026", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Last update 3h ago").assertIsDisplayed()
    }

    private val front = Front(
        listOf(Fronter("Wren", pronouns = "they/them", color = "3f8f73", pk = "abcde"), Fronter("Ash")), more = true, pk = "exmpl",
    )

    @Test
    fun `who's fronting is on rows, with links only for those who have one`() {
        followed(live.copy(front = front))

        for (text in listOf("Wren", "they/them", "Ash", "Someone else")) compose.onNodeWithText(text).assertIsDisplayed()
        compose.onNodeWithText("Wren is fronting").assertDoesNotExist()
        compose.onNodeWithContentDescription("Ash in PluralKit").assertDoesNotExist()
        compose.onNodeWithContentDescription("Wren in PluralKit").performClick()
        compose.onNodeWithContentDescription("View system in PluralKit").performClick()
        assertEquals(
            listOf("https://dash.pluralkit.me/profile/m/abcde", "https://dash.pluralkit.me/profile/s/exmpl"),
            events,
        )
    }

    @Test
    fun `a follow that isn't working shows no one as fronting`() {
        followed(live.copy(front = front, stopped = true))

        compose.onNodeWithText("Stopped receiving").assertIsDisplayed()
        compose.onNodeWithText("Wren").assertDoesNotExist()
        compose.onNodeWithContentDescription("View system in PluralKit").assertDoesNotExist()
    }

    @Test
    fun `a system that shares no history says so, and lists nothing`() {
        followed(live.copy(noHistory = true), listOf(FollowEvent(live.lastText!!, live.lastSwitchedAt!!, now.toEpochMilli())))

        compose.onNodeWithText("They've chosen to share only their latest switch.").assertIsDisplayed()
        compose.onNodeWithText("Wren is fronting").assertIsDisplayed()
        compose.onNodeWithText("Today").assertDoesNotExist()
    }

    @Test
    fun `the follow code can be sent again`() {
        followed(live)

        compose.onNodeWithText("Resend follow code").performClick()

        assertEquals(listOf("send"), events)
    }

    @Test
    fun `a follow code says where to put it, and a new one doesn't add me twice`() {
        assertTrue(followCodeMessage("code", changed = false).contains("tap Enter a follow code."))
        assertTrue(followCodeMessage("code", changed = true).contains("tap my name, and paste it under Enter a new follow code."))
    }

    @Test
    fun `unfollowing asks first`() {
        followed(live)

        compose.onNodeWithText("Unfollow").performClick()
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(emptyList<String>(), events)

        compose.onNodeWithText("Unfollow").performClick()
        compose.onNode(hasText("Unfollow") and hasClickAction() and hasAnyAncestor(isDialog())).performClick()
        assertEquals(listOf("unfollow"), events)
    }

    @Test
    fun `following takes an invite and a name, once it is one, and only once`() {
        var valid = false
        val rotation = StateRestorationTester(compose)
        rotation.setContent {
            PluralWareTheme {
                FollowContent("That isn't a PluralWare invite.", onBack = {}, onFollow = { invite, name -> events += "$invite/$name"; valid })
            }
        }
        compose.onNodeWithText("That isn't a PluralWare invite.").assertIsDisplayed()
        compose.onNodeWithText("Follow").assertIsNotEnabled()

        compose.onNodeWithText("Paste their invite").performTextInput("invite")
        compose.onNodeWithText("Your name, as they'll see it").performTextInput("Me")
        compose.onNodeWithText("Follow").performClick()
        valid = true
        repeat(3) { compose.onNodeWithText("Follow").performClick() }
        rotation.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Follow").performClick()

        assertEquals("one that wasn't, then one that was", listOf("invite/Me", "invite/Me"), events)
    }
}
