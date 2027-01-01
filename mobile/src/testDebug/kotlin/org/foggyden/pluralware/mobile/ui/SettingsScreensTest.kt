package org.foggyden.pluralware.mobile.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import org.foggyden.pluralware.mobile.ui.components.TextForm
import org.foggyden.pluralware.mobile.ui.theme.PluralWareTheme
import org.foggyden.pluralware.mobile.watch.WatchState
import org.foggyden.pluralware.shared.notify.Friend
import org.foggyden.pluralware.shared.notify.NtfyServer
import org.foggyden.pluralware.shared.notify.RelaySettings
import org.foggyden.pluralware.shared.notify.SharingConfig
import org.foggyden.pluralware.shared.preview.PreviewData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SettingsScreensTest {
    @get:Rule val compose = createComposeRule()

    private val events = mutableListOf<String>()
    private var ui by mutableStateOf(SettingsUi())

    private fun show(initial: SettingsUi) {
        ui = initial
        compose.setContent {
            PluralWareTheme {
                SettingsContent(
                    ui,
                    SettingsActions(
                        connect = { events += "connect" },
                        disconnect = { events += "disconnect" },
                        sendToWatch = { events += "send" },
                        hideNames = { events += "hide:$it" },
                        selectInterval = { events += "interval:$it" },
                        setTitle = { events += "title:$it" },
                        named = { events += "named" },
                        friends = { events += "friends" },
                        relay = { events += "relay" },
                        ntfy = { events += "ntfy" },
                        retryWatch = { events += "retryWatch" },
                        openLink = { events += it },
                    ),
                )
            }
        }
    }

    private val kit = Friend.Simple("s1", "Kit", "pw_kit")
    private val rue = Friend.Simple("s2", "Rue", "pw_rue")
    private val config = SharingConfig(title = "Sample", friends = listOf(kit, rue))

    private fun tap(text: String) = compose.onNodeWithText(text).performScrollTo().performClick()

    private fun shown(text: String) = compose.onNodeWithText(text).performScrollTo().assertIsDisplayed()

    private fun absent(vararg texts: String) = texts.forEach { compose.onNodeWithText(it).assertDoesNotExist() }

    @Test
    fun `connected, each row says where it stands and leads to its screen`() {
        val m = PreviewData.members
        show(
            SettingsUi(
                system = PreviewData.system,
                members = m,
                config = config.copy(
                    sharedMemberUuids = setOf(m[0].uuid, m[1].uuid, "deleted"),
                    ntfy = NtfyServer("https://ntfy.example.org"),
                ),
            ),
        )

        shown("Connected as Sample System")
        shown("2 of ${m.size} members")
        shown("2 friends")
        shown("Not set up")
        shown("ntfy.example.org")
        listOf("Who may be named", "Friends", "Relay", "ntfy server", "Privacy policy", "Source code").forEach(::tap)

        assertEquals(
            listOf(
                "named", "friends", "relay", "ntfy",
                "https://github.com/mishan/pluralware/blob/main/PRIVACY.md", "https://github.com/mishan/pluralware",
            ),
            events,
        )
    }

    @Test
    fun `without a token there's Connect, and only the sharing that needs none`() {
        val relay = SharingConfig(relay = RelaySettings("https://relay.example", "a"))
        val cases = listOf(
            Triple(SettingsUi(connected = false), emptyList(), listOf("Friends", "Relay")),
            Triple(SettingsUi(connected = false, config = config), listOf("Friends", "2 friends"), listOf("Relay")),
            Triple(
                SettingsUi(connected = false, config = relay, orphanedRelays = 1),
                listOf("Relay", "1 old relay still has your settings"),
                listOf("Friends"),
            ),
        )
        show(cases.first().first)
        for ((state, there, gone) in cases) {
            ui = state.copy(watch = WatchState.Connected("Pixel Watch"), watchBehind = true)

            shown("Connect your system to share your switches.")
            there.forEach(::shown)
            absent(*gone.toTypedArray())
            absent("Notification title", "Who may be named", "ntfy server", "Refresh while open", "Disconnect", "Watch")
            absent("Your watch doesn't have your latest sharing settings")
        }
        tap("Connect")
        assertEquals(listOf("connect"), events)
    }

    @Test
    fun `old relays still holding settings are told with a token too`() {
        show(SettingsUi(orphanedRelays = 2))

        shown("2 old relays still have your settings")
    }

    @Test
    fun `the relay row says whether it's on, or what's wrong`() {
        fun relay(enabled: Boolean) = SharingConfig(relay = RelaySettings("https://relay.example", "a", enabled = enabled))
        show(SettingsUi(config = relay(true)))
        shown("On")
        ui = SettingsUi(config = relay(false))
        shown("Off")
        ui = SettingsUi(config = relay(true), relayError = "Couldn't reach the relay.")
        shown("Couldn't reach the relay.")
        absent("On")
    }

    @Test
    fun `friends with a problem are counted, and one is named`() {
        show(SettingsUi(config = config))
        shown("2 friends")
        val cases = listOf(
            SettingsUi(config = config, gone = setOf("s1")) to "2 friends - Kit isn't receiving",
            SettingsUi(config = config, failures = mapOf("s2" to "HTTP 500")) to "2 friends - Rue isn't receiving",
            SettingsUi(config = config, gone = setOf("s1"), failures = mapOf("s2" to "x")) to "2 friends - 2 aren't receiving",
            SettingsUi() to "Nobody yet",
        )
        for ((state, says) in cases) {
            ui = state
            shown(says)
        }
    }

    @Test
    fun `a watch left behind is told, on a phone that could have one`() {
        val behind = "Your watch doesn't have your latest sharing settings"
        show(SettingsUi(watchBehind = true, watch = WatchState.NotConnected()))
        for (watch in listOf(WatchState.Checking, WatchState.Unsupported)) {
            ui = ui.copy(watch = watch)
            absent(behind)
        }
        ui = ui.copy(watch = WatchState.Connected("Pixel Watch"))

        shown(behind)
        tap("Try again")

        assertEquals(listOf("retryWatch"), events)
    }

    @Test
    fun `the title is changed by a form that warns who sees it`() {
        compose.setContent {
            PluralWareTheme { TextForm("Notification title", "Sample", { events += "title:$it" }, {}, TITLE_EXPLANATION) }
        }

        compose.onNodeWithText("identifies you to anyone who sees their screen", substring = true).assertIsDisplayed()
        compose.onNode(hasSetTextAction()).performTextReplacement("Us")
        assertEquals(emptyList<String>(), events)
        compose.onNodeWithText("Save").performClick()

        assertEquals(listOf("title:Us"), events)
    }

    @Test
    fun `a phone without Wear OS shows nothing about watches`() {
        show(SettingsUi(watch = WatchState.Unsupported))

        absent("Watch", "Send to watch", "Hide names")
    }

    @Test
    fun `the watch card says where the watch stands, and its button sends`() {
        show(SettingsUi(watch = WatchState.Sending))
        listOf(
            WatchCard(WatchState.NotConnected(), "No watch is connected", "Send to watch"),
            WatchCard(WatchState.Connected("Pixel Watch"), "Pixel Watch is connected.", "Send to watch"),
            WatchCard(WatchState.Sent("Pixel Watch"), "Sent to Pixel Watch.", "Resend"),
            WatchCard(WatchState.Failed("Couldn't reach your watch."), "Couldn't reach your watch.", "Try again"),
            WatchCard(WatchState.Sending, "Sending to your watch…", button = null),
        ).forEach { (state, message, button) ->
            ui = SettingsUi(watch = state)
            events.clear()
            compose.onNodeWithText(message, substring = true).performScrollTo().assertIsDisplayed()
            if (button == null) {
                absent("Send to watch", "Send again", "Resend", "Try again")
            } else {
                tap(button)
                assertEquals("$state", listOf("send"), events)
            }
        }
    }

    @Test
    fun `names on the watch face can be hidden and shown, connected or not`() {
        show(SettingsUi(watch = WatchState.NotConnected()))
        compose.onNodeWithText("Hide names").performScrollTo().assertIsOff().performClick()
        ui = SettingsUi(watch = WatchState.Connected("Pixel Watch"), hideNames = true)
        compose.onNodeWithText("Hide names").performScrollTo().assertIsOn().performClick()
        assertEquals(listOf("hide:true", "hide:false"), events)
    }

    private data class WatchCard(val state: WatchState, val message: String, val button: String?)

    @Test
    fun `disconnecting asks first, and cancel keeps you connected`() {
        show(SettingsUi())

        tap("Disconnect")
        compose.onNodeWithText("Disconnect?").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()

        assertTrue(events.isEmpty())
        compose.onNodeWithText("Disconnect?").assertDoesNotExist()
    }

    @Test
    fun `confirming disconnects`() {
        show(SettingsUi())

        tap("Disconnect")
        compose.onNode(hasText("Disconnect") and hasClickAction() and hasAnyAncestor(isDialog())).performClick()

        assertEquals(listOf("disconnect"), events)
    }

    @Test
    fun `while disconnecting, the button waits`() {
        show(SettingsUi(signingOut = true))

        compose.onNodeWithText("Disconnecting…").assertIsDisplayed()
        compose.onNode(hasText("Disconnecting…") and hasClickAction()).assertIsNotEnabled()
    }

    @Test
    fun `the refresh interval shows the choice and changes it`() {
        show(SettingsUi())
        shown("Every minute")

        tap("Refresh while open")
        compose.onNode(hasText("Every minute") and hasAnyAncestor(isDialog())).assertIsSelected()
        compose.onNodeWithText("Every 5 minutes").performScrollTo().performClick()

        assertEquals(listOf("interval:MIN_5"), events)
    }
}
