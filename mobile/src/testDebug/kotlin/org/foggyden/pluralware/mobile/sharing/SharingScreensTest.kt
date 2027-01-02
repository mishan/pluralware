package org.foggyden.pluralware.mobile.sharing

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import org.foggyden.pluralware.mobile.ui.LocalClock
import org.foggyden.pluralware.mobile.ui.components.TextForm
import org.foggyden.pluralware.mobile.ui.components.SEARCH_FROM
import org.foggyden.pluralware.mobile.ui.theme.PluralWareTheme
import org.foggyden.pluralware.shared.notify.FollowCode
import org.foggyden.pluralware.shared.notify.Friend
import org.foggyden.pluralware.shared.notify.LastSent
import org.foggyden.pluralware.shared.notify.NO_CONNECTION
import org.foggyden.pluralware.shared.notify.NtfyServer
import org.foggyden.pluralware.shared.notify.RelaySettings
import org.foggyden.pluralware.shared.notify.SendOutcome
import org.foggyden.pluralware.shared.preview.PreviewData
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SharingScreensTest {
    @get:Rule val compose = createComposeRule()

    private val events = mutableListOf<String>()
    private val alex = Friend.Private("p1", "Alex", FollowCode("Alex", "https://push.example/1", "p256dh", "auth"))
    private val kit = Friend.Simple("s1", "Kit", "pw_kit")
    private val server = Friend.Discord("d1", "Server", "123456789012345678", "tok_en")
    private val now = Instant.parse("2026-01-15T12:00:00Z")

    private fun tap(text: String) = compose.onNodeWithText(text).performScrollTo().performClick()

    private fun shown(text: String) = compose.onNodeWithText(text, substring = true).performScrollTo().assertIsDisplayed()

    private fun absent(text: String) = compose.onNodeWithText(text, substring = true).assertDoesNotExist()

    private fun type(label: String, value: String) =
        compose.onNode(hasSetTextAction() and hasText(label, substring = true)).performScrollTo().performTextReplacement(value)

    // Who may be named

    @Test
    fun `tapping a member's name ticks and unticks them`() {
        val member = PreviewData.members[0]
        var shared by mutableStateOf(emptySet<String>())
        compose.setContent {
            PluralWareTheme {
                NamedContent(
                    loading = false, loadError = null, members = listOf(member), shared = shared,
                    onBack = {}, onToggle = { shared = if (it in shared) shared - it else shared + it }, onRetry = {},
                )
            }
        }
        val row = compose.onNode(isToggleable())
        row.assertIsOff()

        compose.onNodeWithText(member.displayLabel).performClick()
        row.assertIsOn()
        compose.onNodeWithText(member.displayLabel).performClick()
        row.assertIsOff()
    }

    @Test
    fun `a list grown too short to search shows everyone in it`() {
        val many = List(SEARCH_FROM + 1) { PreviewData.members[0].copy(uuid = "u$it", name = "Member $it", displayName = null) }
        var members by mutableStateOf(many)
        compose.setContent {
            PluralWareTheme {
                NamedContent(
                    loading = false, loadError = null, members = members, shared = emptySet(),
                    onBack = {}, onToggle = {}, onRetry = {},
                )
            }
        }
        type("Search members", "Member 0")
        absent("Member 1")

        members = many.take(2)

        shown("Member 1")
    }

    // Friends

    private fun friends(readOnly: Boolean) = compose.setContent {
        PluralWareTheme {
            FriendsContent(
                friends = listOf(server, kit), gone = setOf("d1"), failures = mapOf("s1" to "HTTP 500"),
                frontIsPrivate = true, readOnly = readOnly,
                onBack = {}, onAdd = { events += "add" }, onCode = { events += "code" }, onOpen = { events += "open:$it" },
            )
        }
    }

    @Test
    fun `a Discord channel shows its name, never its link, and why it stopped`() {
        friends(readOnly = false)

        shown("Server")
        shown("Discord webhook")
        absent("tok_en")
        shown("Discord deleted or reset this webhook")
        shown("The ntfy server had a problem (HTTP 500)")
        shown("Your front is private in PluralKit")
        tap("Add a friend")
        tap("Enter a follow code")
        tap("Kit")
        assertEquals(listOf("add", "code", "open:s1"), events)
    }

    @Test
    fun `without a token friends can be read and nothing else`() {
        friends(readOnly = true)

        shown("Connect your system to change these.")
        absent("Add a friend")
        absent("Enter a follow code")
        compose.onNode(hasText("Kit") and hasClickAction()).assertDoesNotExist()
    }

    // One friend

    private data class Detail(
        val friend: Friend,
        val gone: Boolean = false,
        val failure: String? = null,
        val lastSent: LastSent? = null,
        val relaySends: Boolean = false,
        val testing: Boolean = false,
        val testResult: SendOutcome? = null,
    )

    private var detail by mutableStateOf(Detail(alex))

    private fun friend(initial: Detail) {
        detail = initial
        compose.setContent {
            CompositionLocalProvider(LocalClock provides Clock.fixed(now, ZoneOffset.UTC)) {
                PluralWareTheme {
                    with(detail) {
                        FriendContent(
                            friend, gone, failure, lastSent, relaySends, testing, testResult, codeError = null,
                            actions = FriendActions(
                                test = { events += "test" },
                                newCode = { events += "code:$it"; true },
                                history = { events += "history:$it" },
                                details = { events += "details:$it" },
                                links = { events += "links:$it" },
                                rename = { events += "rename:$it" },
                                remove = { events += "remove" },
                            ),
                        )
                    }
                }
            }
        }
    }

    @Test
    fun `a friend's screen says what they were last sent, and how sending goes`() {
        friend(Detail(alex))
        val fromPhone = " This went from your phone, not your relay."
        val cases = listOf(
            Detail(alex) to listOf("Nothing sent from this phone yet.", "Only switches made in PluralWare are sent."),
            Detail(alex, lastSent = LastSent("Bea is fronting", now.minusSeconds(7200).toEpochMilli())) to
                listOf("Last sent from this phone: \"Bea is fronting\", 2h ago"),
            Detail(alex, relaySends = true) to
                listOf("Your relay sends your switches, so what it sends isn't listed here.", "Your relay sends your switches without these."),
            Detail(alex, gone = true) to listOf("Stopped receiving. Ask them for a new follow code."),
            Detail(kit, failure = "HTTP 403") to listOf("The ntfy server refused (HTTP 403)."),
            Detail(alex, testResult = SendOutcome.Delivered) to listOf("Sent. Ask them if it arrived."),
            Detail(kit, testResult = SendOutcome.Delivered, relaySends = true) to
                listOf("Sent. Ask them if it arrived.$fromPhone"),
            Detail(alex, testResult = SendOutcome.Failed("HTTP 500")) to listOf("Their push service had a problem (HTTP 500)."),
            Detail(server, testResult = SendOutcome.Gone) to listOf("It didn't arrive."),
        )
        for ((state, says) in cases) {
            detail = state
            says.forEach(::shown)
        }
        absent(fromPhone)
    }

    @Test
    fun `seeing history, pictures and links can be turned on and off, where they can be`() {
        friend(Detail(alex))
        for (on in listOf(true, false)) {
            detail = Detail(alex.copy(history = on, details = !on, links = on))
            for ((title, isOn) in listOf("Can see history" to on, "Show pictures and pronouns" to !on, "Link to PluralKit" to on)) {
                compose.onNode(isToggleable() and hasText(title)).performScrollTo().run { if (isOn) assertIsOn() else assertIsOff() }.performClick()
            }
        }
        assertEquals(listOf("history:false", "details:true", "links:false", "history:true", "details:false", "links:true"), events)

        for ((to, says) in listOf(kit to "stay in their ntfy app", server to "stay in the channel")) {
            detail = Detail(to)
            shown(says)
            compose.onNode(isToggleable()).assertDoesNotExist()
        }
    }

    @Test
    fun `a test can be sent to every kind of friend, one at a time`() {
        friend(Detail(alex))
        for (to in listOf(alex, kit, server)) {
            detail = Detail(to)
            events.clear()
            tap("Send a test")
            assertEquals(to.label, listOf("test"), events)

            detail = Detail(to, testing = true)
            compose.onNodeWithText("Sending...").assertIsNotEnabled()
        }
    }

    @Test
    fun `only a Private friend takes a new follow code`() {
        friend(Detail(kit))
        absent("Enter a new follow code")

        detail = Detail(alex)
        type("Enter a new follow code", "abc")
        tap("Save")

        assertEquals(listOf("code:abc"), events)
    }

    @Test
    fun `removing asks first, saying what adding them back takes`() {
        friend(Detail(alex))
        val cases = listOf(
            alex to "a new follow code.",
            kit to "to send them a new topic.",
            server to "the webhook link. To stop the link working, delete the webhook in Discord.",
        )
        for ((to, needs) in cases) {
            detail = Detail(to)
            events.clear()
            tap("Remove")
            compose.onNodeWithText("Remove ${to.label}?").assertIsDisplayed()
            compose.onNodeWithText("To add them back you'll need $needs", substring = true).assertIsDisplayed()
            compose.onNodeWithText("Cancel").performClick()
            assertEquals(emptyList<String>(), events)

            tap("Remove")
            compose.onNode(hasText("Remove") and hasClickAction() and hasAnyAncestor(isDialog())).performClick()
            assertEquals(listOf("remove"), events)
        }
    }

    @Test
    fun `renaming won't take a blank name`() {
        compose.setContent {
            PluralWareTheme { TextForm("Rename", "Alex", { events += "rename:$it" }, {}, canBeBlank = false) }
        }
        val field = compose.onNode(hasSetTextAction())

        field.performTextReplacement(" ")
        compose.onNodeWithText("Save").assertIsNotEnabled()
        field.performTextReplacement("Lee")
        compose.onNodeWithText("Save").performClick()

        assertEquals(listOf("rename:Lee"), events)
    }

    // Adding one

    private var ntfy by mutableStateOf<NtfyServer?>(null)
    private var topic by mutableStateOf<String?>(null)
    private var testing by mutableStateOf(false)

    private fun addFriend() = compose.setContent {
        PluralWareTheme {
            AddFriendContent(
                frontIsPrivate = true, ntfy = ntfy, newTopicUrl = topic, discordError = null, discordTesting = testing,
                actions = AddFriendActions(
                    invite = { it("https://example.org/#invite") },
                    shareInvite = { events += "share:$it" },
                    enterCode = { events += "code" },
                    setUpNtfy = { events += "ntfy" },
                    addSimple = { events += "simple:$it" },
                    shareTopic = { events += "topic:$it" },
                    dismissTopic = { events += "done" },
                    addDiscord = { url, label -> events += "discord:$url:$label" },
                ),
            )
        }
    }

    @Test
    fun `nothing is picked at first, so no form shows`() {
        addFriend()

        shown("Your front is private in PluralKit")
        listOf("PluralWare or a web browser", "The ntfy app", "A Discord channel").forEach {
            compose.onNodeWithText(it).assertIsNotSelected()
        }
        absent("Invite a friend")
        absent("Friend's name")
        absent("Webhook link")
    }

    @Test
    fun `a Private friend is invited, then their code entered`() {
        addFriend()
        tap("PluralWare or a web browser")

        tap("Invite a friend")
        tap("Share link")
        shown("When they send back a follow code, enter it under Friends.")
        tap("Enter a follow code")

        assertEquals(listOf("share:https://example.org/#invite", "code"), events)
    }

    @Test
    fun `an ntfy friend needs a server first, then gets a topic to share`() {
        addFriend()
        tap("The ntfy app")
        absent("Friend's name")
        tap("Set up an ntfy server")

        ntfy = NtfyServer("https://ntfy.example.org")
        type("Friend's name", "Kit")
        tap("Add friend")
        topic = "https://ntfy.example.org/pw_kit"
        shown("https://ntfy.example.org/pw_kit")
        tap("Share")
        tap("Done")

        assertEquals(listOf("ntfy", "simple:Kit", "topic:https://ntfy.example.org/pw_kit", "done"), events)
    }

    @Test
    fun `adding a Discord channel hands over the link and name, once at a time`() {
        addFriend()
        tap("A Discord channel")

        type("Name", "Server")
        type("Webhook link", "https://discord.com/api/webhooks/1/t")
        tap("Post a test message and add")
        testing = true
        compose.onNodeWithText("Posting a test message…").assertIsNotEnabled()

        assertEquals(listOf("discord:https://discord.com/api/webhooks/1/t:Server"), events)
    }

    // The relay

    @Test
    fun `without a token the relay screen has only the old relays`() {
        val old = RelaySettings("https://old.example", "a")
        compose.setContent {
            PluralWareTheme {
                RelayContent(
                    connected = false, relay = RelaySettings("https://relay.example", "b"), configured = true,
                    error = null, removeFailed = false, orphans = listOf(old),
                    actions = RelayActions(retryOrphans = { events += "retry" }, forget = { events += "forget:${it.url}" }),
                )
            }
        }

        absent("Its admin secret")
        absent("Remove relay")
        compose.onNodeWithContentDescription("Retry https://old.example").performClick()
        compose.onNodeWithContentDescription("Forget https://old.example").performClick()
        assertEquals("asked first", listOf("retry"), events)
        compose.onNode(hasText("Forget") and hasAnyAncestor(isDialog())).performClick()

        assertEquals(listOf("retry", "forget:https://old.example"), events)
    }

    @Test
    fun `the whole send-through-the-relay row toggles it`() {
        compose.setContent {
            PluralWareTheme {
                RelayContent(
                    connected = true, relay = RelaySettings("https://relay.example", "b", signingToken = "t"),
                    configured = true, error = null, removeFailed = false, orphans = emptyList(),
                    actions = RelayActions(enable = { events += "enable:$it" }),
                )
            }
        }
        compose.onNode(isToggleable()).assertIsOff()

        tap("Send through the relay")

        assertEquals(listOf("enable:true"), events)
    }

    @Test
    fun `removing the relay asks first`() {
        compose.setContent {
            PluralWareTheme {
                RelayContent(
                    connected = true, relay = RelaySettings("https://relay.example", "b"), configured = true,
                    error = null, removeFailed = false, orphans = emptyList(), actions = RelayActions(remove = { events += "remove" }),
                )
            }
        }

        tap("Remove relay")
        assertEquals(emptyList<String>(), events)
        compose.onNode(hasText("Remove") and hasAnyAncestor(isDialog())).performClick()

        assertEquals(listOf("remove"), events)
    }

    // Secrets

    @Test
    fun `no secret typed into a form is handed to the system with the screen's saved state`() {
        val forms = listOf<Pair<String, @Composable () -> Unit>>(
            "Access token" to { NtfyContent(null, null, onBack = {}, onSave = { _, _ -> }) },
            "Its admin secret" to { Relay(null) },
            "Token from PluralKit" to { Relay(RelaySettings("https://relay.example", "b")) },
            "Their follow code" to { FollowCodeContent(null, onBack = {}, onAdd = { _, _ -> }) },
            "Enter a new follow code" to {
                FriendContent(alex, false, null, null, false, false, null, null, FriendActions())
            },
            "Webhook link" to { AddFriendContent(false, null, null, null, false, AddFriendActions()) },
        )
        var form by mutableStateOf(0)
        val saved = SaveableStateRegistry(null) { true }
        compose.setContent {
            CompositionLocalProvider(LocalSaveableStateRegistry provides saved) {
                PluralWareTheme { key(form) { forms[form].second() } }
            }
        }
        for ((i, case) in forms.withIndex()) {
            form = i
            compose.waitForIdle()
            if (case.first == "Webhook link") tap("A Discord channel")
            type(case.first, "s3cret")
            if (case.first == "Their follow code") type("Name (optional)", "Kit")
            val state = saved.performSave().values.flatten().joinToString { ((it as? State<*>)?.value ?: it).toString() }

            assertEquals(case.first, false, "s3cret" in state)
            if (case.first == "Their follow code") assertEquals("the rest is kept", true, "Kit" in state)
        }
    }

    @Composable
    private fun Relay(relay: RelaySettings?) =
        RelayContent(true, relay, configured = false, error = null, removeFailed = false, orphans = emptyList(), actions = RelayActions())

    // Plain words

    @Test
    fun `each reason a send fails reads plainly`() {
        val later = "That's usually brief."
        val cases = listOf(
            Triple(alex, true, null) to "Stopped receiving. Ask them for a new follow code.",
            Triple(server, true, "HTTP 500") to
                "Discord deleted or reset this webhook. Make a new one and add the channel again.",
            Triple(alex, false, null) to null,
            Triple(alex, false, "HTTP 500 (BadThing)") to "Their push service had a problem (HTTP 500). $later",
            Triple(kit, false, "HTTP 429") to "The ntfy server had a problem (HTTP 429). $later",
            Triple(server, false, "HTTP 503") to "Discord had a problem (HTTP 503). $later",
            Triple(kit, false, "HTTP 401") to "The ntfy server refused (HTTP 401). Check its access token.",
            Triple(alex, false, "HTTP 403") to "The last send failed: HTTP 403",
            Triple(alex, false, NO_CONNECTION + "timeout") to "Couldn't reach their push service.",
            Triple(kit, false, NO_CONNECTION + "timeout") to "Couldn't reach the ntfy server.",
            Triple(server, false, NO_CONNECTION + "Couldn't reach Discord (X)") to "Couldn't reach Discord.",
            Triple(kit, false, "no ntfy server") to "The last send failed: no ntfy server",
        )
        for ((case, says) in cases) {
            val (friend, gone, reason) = case
            assertEquals("$case", says, friendProblem(friend, gone, reason))
        }
    }
}
