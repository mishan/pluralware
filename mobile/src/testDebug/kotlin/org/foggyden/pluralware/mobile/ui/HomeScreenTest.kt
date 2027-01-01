package org.foggyden.pluralware.mobile.ui

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import java.time.Instant
import java.time.temporal.ChronoUnit
import org.foggyden.pluralware.mobile.ui.screens.HomeActions
import org.foggyden.pluralware.mobile.ui.screens.HomeContent
import org.foggyden.pluralware.mobile.ui.screens.YourSystem
import org.foggyden.pluralware.mobile.ui.theme.PluralWareTheme
import org.foggyden.pluralware.shared.model.Switch
import org.foggyden.pluralware.shared.notify.Follow
import org.foggyden.pluralware.shared.preview.PreviewData
import org.foggyden.pluralware.shared.ui.state.FronterStreak
import org.foggyden.pluralware.shared.ui.state.FrontersState
import org.foggyden.pluralware.shared.ui.state.UiState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class HomeScreenTest {
    @get:Rule val compose = createComposeRule()

    private val m = PreviewData.members
    private val now = Instant.now()
    private val current = Switch("now", now.minus(45, ChronoUnit.MINUTES), listOf(m[0], m[3]))
    private val live = Follow(
        "a", "The Orchard", vapid = "v", myName = "Me", followCode = "code",
        lastText = "Wren is fronting", lastSwitchedAt = now.minus(3, ChronoUnit.HOURS).toString(),
    )
    private val events = mutableListOf<String>()

    private var system by mutableStateOf<YourSystem>(YourSystem.NotConnected(dismissed = false))
    private var follows by mutableStateOf(emptyList<Follow>())
    private var notificationsOn by mutableStateOf(true)

    private fun home(system: YourSystem, vararg follows: Follow) {
        this.system = system
        this.follows = follows.toList()
        compose.setContent {
            PluralWareTheme {
                HomeContent(
                    this.system, this.follows, notificationsOn,
                    HomeActions(
                        switch = { events += "switch" },
                        history = { events += "history" },
                        members = { events += "members" },
                        settings = { events += "settings" },
                        refresh = { events += "refresh" },
                        retry = { events += "retry" },
                        connect = { events += "connect" },
                        reconnect = { events += "reconnect" },
                        dismissConnect = { events += "dismiss:$it" },
                        follow = { events += "follow" },
                        openFollow = { events += "open:${it.instance}" },
                        sendCode = { events += "send:${it.instance}" },
                        retryFollow = { events += "again:${it.instance}" },
                        turnOnNotifications = { events += "notifications" },
                    ),
                )
            }
        }
    }

    private fun connected(state: FrontersState) = YourSystem.Connected(UiState.Content(state))
    private fun failed(message: String, unauthorized: Boolean = false) =
        YourSystem.Connected(UiState.Error(message, unauthorized))

    private fun scrollTo(text: String) = compose.onNode(hasScrollAction()).performScrollToNode(hasText(text))

    @Test
    fun `your system shows each fronter with how long they've fronted`() {
        home(
            connected(
                FrontersState(
                    switch = current,
                    streaks = mapOf(
                        m[0].uuid to FronterStreak(current.timestamp),
                        m[3].uuid to FronterStreak(now.minus(3, ChronoUnit.DAYS), truncated = true),
                    ),
                ),
            ),
        )

        compose.onNodeWithText("Fronting now").assertIsDisplayed()
        compose.onNodeWithText("Since 45m ago").assertIsDisplayed()
        compose.onNodeWithText("Alex").assertIsDisplayed()
        compose.onNodeWithText("she/her · fronting for 45m").assertIsDisplayed()
        compose.onNodeWithText("she/they · fronting for >3d").assertIsDisplayed()
    }

    @Test
    fun `home's buttons go where they say`() {
        home(connected(FrontersState(current)))

        listOf("Switch", "History", "Members", "Follow someone").forEach { compose.onNodeWithText(it).performClick() }
        compose.onNodeWithContentDescription("Settings").performClick()

        assertEquals(listOf("switch", "history", "members", "follow", "settings"), events)
    }

    @Test
    fun `the systems you follow show whatever state your own is in`() {
        val states = mapOf(
            YourSystem.Connected(UiState.Loading) to "Your system",
            failed("Couldn't reach PluralKit.") to "Couldn't reach PluralKit.",
            failed("No longer accepted.", unauthorized = true) to "Signed out by PluralKit",
            connected(FrontersState(null)) to "No switches yet",
            connected(FrontersState(Switch("out", now.minus(2, ChronoUnit.HOURS), emptyList()))) to "Switched out 2h ago",
            connected(FrontersState(current, refreshFailed = true)) to "Couldn't refresh",
            YourSystem.NotConnected(dismissed = false) to "Connect",
            YourSystem.NotConnected(dismissed = true) to "Your system: not connected",
        )
        home(states.keys.first(), live)
        for ((state, says) in states) {
            system = state
            compose.onNodeWithText(says).assertIsDisplayed()
            scrollTo("Wren is fronting")
            compose.onNodeWithText("Wren is fronting").assertIsDisplayed()
            compose.onNodeWithText("Last update 3h ago").assertIsDisplayed()
        }
    }

    @Test
    fun `your system can be tried again, and a rejected token replaced`() {
        home(failed("Couldn't reach PluralKit."))
        compose.onNodeWithText("Retry").performClick()

        system = connected(FrontersState(current, refreshFailed = true))
        compose.onNodeWithText("Alex").assertIsDisplayed()
        compose.onNodeWithText("Retry").performClick()

        system = failed("No longer accepted.", unauthorized = true)
        compose.onNodeWithText("Retry").assertDoesNotExist()
        compose.onNodeWithText("Switch").assertDoesNotExist()
        compose.onNodeWithText("Reconnect").performClick()

        assertEquals(listOf("retry", "refresh", "reconnect"), events)
    }

    @Test
    fun `without an account, connecting is offered, can be put away and got back`() {
        home(YourSystem.NotConnected(dismissed = false))
        compose.onNodeWithText("Connect").performClick()
        compose.onNodeWithText("Not now").performClick()

        system = YourSystem.NotConnected(dismissed = true)
        compose.onNodeWithText("Connect").assertDoesNotExist()
        compose.onNodeWithText("Your system: not connected").performClick()
        compose.onNode(hasText("Follow someone") and hasClickAction()).performClick()
        compose.onNodeWithText("Switch").assertDoesNotExist()
        compose.onNodeWithContentDescription("Settings").performClick()

        assertEquals(listOf("connect", "dismiss:true", "dismiss:false", "follow", "settings"), events)
    }

    @Test
    fun `putting the offer to connect away is remembered`() {
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("home", Context.MODE_PRIVATE)

        ConnectPrompt(prefs).setDismissed(true)

        assertEquals(true, ConnectPrompt(prefs).dismissed.value)
    }

    @Test
    fun `a new switch scrolls Home to the top, and coming back to it doesn't`() {
        val restoration = StateRestorationTester(compose)
        val many = (1..12).map { live.copy(instance = "$it", system = "System $it") }
        system = connected(FrontersState(null))
        restoration.setContent { PluralWareTheme { HomeContent(system, many, notificationsOn = true, HomeActions()) } }
        scrollTo("System 12")

        system = connected(FrontersState(current))
        compose.onNodeWithText("Fronting now").assertIsDisplayed()
        scrollTo("System 12")

        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("System 12").assertIsDisplayed()

        system = connected(FrontersState(current.copy(uuid = "newer")))
        compose.onNodeWithText("Fronting now").assertIsDisplayed()
    }

    @Test
    fun `a follow says what's left to do, and its button does it`() {
        val new = live.copy(lastText = null, lastSwitchedAt = null)
        val cases = listOf(
            Triple(new.copy(followCode = null), "Setting up", "Try again" to "again:a"),
            Triple(new, "One step left: send your follow code", "Send follow code" to "send:a"),
            Triple(live, "Wren is fronting", null),
            Triple(live.copy(codeChanged = true), "Your follow code changed", "Send new follow code" to "send:a"),
            Triple(live.copy(problem = "No push distributor found."), "No push distributor found.", "Try again" to "again:a"),
            Triple(live.unregistered(), "Stopped receiving", "Follow again" to "again:a"),
        )
        val buttons = cases.mapNotNull { it.third?.first }.distinct()
        home(YourSystem.NotConnected(dismissed = true))
        for ((follow, says, button) in cases) {
            follows = listOf(follow)
            events.clear()
            compose.onNodeWithText(says).assertIsDisplayed()
            buttons.filter { it != button?.first }.forEach { compose.onNodeWithText(it).assertDoesNotExist() }
            button?.let { compose.onNodeWithText(it.first).performClick() }
            compose.onNodeWithText("The Orchard").performClick()
            assertEquals(says, listOfNotNull(button?.second, "open:a"), events)
        }
    }

    @Test
    fun `notifications being off matters only to someone following`() {
        notificationsOn = false
        home(YourSystem.NotConnected(dismissed = true))
        compose.onNodeWithText("Notifications are off").assertDoesNotExist()

        follows = listOf(live)
        compose.onNodeWithText("Turn on").performClick()
        assertEquals(listOf("notifications"), events)

        notificationsOn = true
        compose.onNodeWithText("Notifications are off").assertDoesNotExist()
    }
}
