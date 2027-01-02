package org.foggyden.pluralware.wear.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationAttributes
import android.os.VibrationAttributes.USAGE_HARDWARE_FEEDBACK
import android.os.Vibrator
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.AccessibilityManager
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.CompletableDeferred
import org.foggyden.pluralware.shared.api.PluralKitHttpException
import org.foggyden.pluralware.shared.model.Member
import org.foggyden.pluralware.shared.model.Switch
import org.foggyden.pluralware.shared.model.SystemInfo
import org.foggyden.pluralware.shared.preview.PreviewData
import org.foggyden.pluralware.shared.repository.PluralKitRepository
import org.foggyden.pluralware.shared.settings.AppSettings
import org.foggyden.pluralware.shared.settings.InMemorySettingsStore
import org.foggyden.pluralware.shared.settings.RefreshInterval
import org.foggyden.pluralware.wear.ReadOnlyPluralKitClient
import org.foggyden.pluralware.wear.ui.components.ErrorScreen
import org.foggyden.pluralware.wear.ui.components.MemberChip
import org.foggyden.pluralware.wear.ui.screens.FrontersScreen
import org.foggyden.pluralware.wear.ui.screens.HistoryScreen
import org.foggyden.pluralware.wear.ui.screens.MemberPickerScreen
import org.foggyden.pluralware.wear.ui.theme.PluralWareTheme
import org.foggyden.pluralware.wear.ui.theme.PluralWareTokens
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowPowerManager

/** The watch's screens, driven through a fake PluralKit on a small round watch. */
@RunWith(RobolectricTestRunner::class)
class WatchScreensTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val m = PreviewData.members
    private val now = Instant.now()
    private var current = Switch("now", now.minus(45, ChronoUnit.MINUTES), listOf(m[0], m[3]))
    private var history = listOf(
        current,
        Switch("s2", now.minus(3, ChronoUnit.HOURS), listOf(m[1])),
        Switch("s3", now.minus(2, ChronoUnit.DAYS), listOf(m[2], m[4], m[5])),
        Switch("s4", now.minus(5, ChronoUnit.DAYS), listOf(m[5])),
    )

    private val registered = mutableListOf<List<String>>()
    private var failure: Exception? = null
    private var offline = false
    private var fetches = 0
    private var answer: CompletableDeferred<Unit>? = null
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val owner = object : LifecycleOwner {
        val registry = LifecycleRegistry(this).apply { currentState = Lifecycle.State.RESUMED }
        override val lifecycle get() = registry
    }
    private val events = mutableListOf<String>()
    private var patience = 0L
    private val accessibility = object : AccessibilityManager {
        override fun calculateRecommendedTimeoutMillis(
            originalTimeoutMillis: Long, containsIcons: Boolean, containsText: Boolean, containsControls: Boolean,
        ) = maxOf(originalTimeoutMillis, patience)
    }

    private val client = object : ReadOnlyPluralKitClient() {
        private fun check() {
            failure?.let { throw it }
        }
        override suspend fun getOwnSystem(): SystemInfo = PreviewData.system
        override suspend fun getOwnMembers(): List<Member> = m.also { check() }
        override suspend fun getCurrentFronters(): Switch = current.also { check(); fetches++ }
        override suspend fun getRecentSwitches(limit: Int): List<Switch> = history.also { check() }
        override suspend fun registerSwitch(memberUuids: List<String>): Switch {
            check()
            answer?.await()
            if (offline) throw IOException("Network unreachable")
            registered += memberUuids
            return Switch("new", now, m.filter { it.uuid in memberUuids })
        }
    }

    private fun show(content: @Composable () -> Unit) {
        compose.setContent { PluralWareTheme { content() } }
        compose.waitForIdle()
    }

    private fun picker() {
        val repository = PluralKitRepository(client)
        show {
            CompositionLocalProvider(LocalLifecycleOwner provides owner, LocalAccessibilityManager provides accessibility) {
                MemberPickerScreen(repository, onDone = { events += "done" }, onSignOut = { events += "signout" })
            }
        }
        pass(500)
    }

    private fun scrollTo(text: String) = compose.onNode(hasScrollAction()).performScrollToNode(hasText(text))

    @Test
    fun `the picker puts deselect all above the members`() {
        picker()

        val deselect = compose.onNodeWithText("Deselect all").getUnclippedBoundsInRoot()
        val first = compose.onNodeWithText(m[0].name).getUnclippedBoundsInRoot()
        assertTrue(deselect.bottom <= first.top)
    }

    private fun row(member: Member) = compose.onNode(hasText(member.name) and hasClickAction())

    @Test
    fun `the picker opens with a member in full view`() {
        picker()
        assertTrue(row(m[0]).getUnclippedBoundsInRoot().bottom <= compose.onNodeWithText("Switch").getUnclippedBoundsInRoot().top)
    }

    @Test
    fun `the picker lists who's fronting, then who was lately, then the rest`() {
        history = listOf(current, Switch("before", now.minus(3, ChronoUnit.HOURS), listOf(m[5])))
        picker()
        for (heading in listOf("Fronting now" to m[0], "Recent" to m[5], "Everyone else" to m[1])) {
            scrollTo(heading.second.name)
            val above = compose.onNodeWithText(heading.first).getUnclippedBoundsInRoot()
            assertTrue(heading.first, above.bottom <= row(heading.second).getUnclippedBoundsInRoot().top)
        }
    }

    @Test
    fun `switch is in view however many members there are, and covers none of them at the end`() {
        picker()
        compose.onNodeWithText("Switch").assertIsDisplayed()
        val button = compose.onNodeWithText("Switch").getUnclippedBoundsInRoot()

        // From the bottom edge, on the button.
        compose.onNode(hasScrollAction()).performTouchInput { repeat(6) { swipeUp() } }
        compose.waitForIdle()

        assertEquals(button, compose.onNodeWithText("Switch").getUnclippedBoundsInRoot())
        assertTrue(row(m.last()).getUnclippedBoundsInRoot().bottom <= button.top)
    }

    @Test
    fun `a picked row says so, and which place it has`() {
        picker()

        row(m[0]).assertIsOn().assert(hasStateDescription("Fronting, number 1"))
        scrollTo(m[1].name)
        row(m[1]).assertIsOff().assert(hasStateDescription("Not fronting"))
    }

    /** Android's own clock, which the wait to send runs on. */
    private fun pass(millis: Long) {
        compose.waitForIdle()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))
        compose.waitForIdle()
    }

    private fun pickTwo() {
        compose.onNodeWithText("Deselect all").performClick()
        for (member in listOf(m[2], m[1])) {
            scrollTo(member.name)
            // Scrolled only just into view, it can be behind the button.
            while (row(member).getUnclippedBoundsInRoot().bottom > compose.onNodeWithText("Switch").getUnclippedBoundsInRoot().top) {
                compose.onNode(hasScrollAction()).performTouchInput { swipeUp(centerY, centerY - 60f, durationMillis = 400) }
                compose.waitForIdle()
            }
            row(member).performClick()
        }
        compose.onNodeWithText("Switch").performClick()
        pass(500)
    }

    private val felt get() = shadowOf(context.getSystemService(Vibrator::class.java))

    @Test
    fun `a switch names who it's to, in tap order, for five seconds before it's logged`() {
        picker()
        pickTwo()

        compose.onNodeWithText("${m[2].name}, ${m[1].name}", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Undo").assertIsDisplayed()
        pass(4_400)
        assertEquals(emptyList<List<String>>(), registered)

        pass(200)
        assertEquals(listOf(listOf(m[2].uuid, m[1].uuid)), registered)
        assertArrayEquals(longArrayOf(0, 60), felt.pattern)
        assertEquals("or Android drops it once the wrist is down", USAGE_HARDWARE_FEEDBACK, (felt.vibrationAttributesFromLastVibration as VibrationAttributes).usage)
        pass(2_000)
        assertEquals(listOf("done"), events)
    }

    @Test
    fun `undo goes back to the picker with nothing logged and the same people picked`() {
        picker()
        pickTwo()

        compose.onNodeWithText("Undo").performClick()
        pass(10_000)

        assertEquals(emptyList<List<String>>(), registered)
        compose.onNodeWithText("Undo").assertDoesNotExist()
        row(m[1]).assertIsOn()
    }

    @Test
    fun `lowering the wrist logs it without waiting`() {
        picker()
        pickTwo()

        compose.runOnUiThread { owner.registry.currentState = Lifecycle.State.STARTED }
        compose.waitForIdle()
        assertEquals(listOf(listOf(m[2].uuid, m[1].uuid)), registered)
    }

    @Test
    fun `the screen dimming logs it without waiting, though the app stays in front`() {
        picker()
        pickTwo()

        context.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
        pass(0)
        assertEquals(listOf(listOf(m[2].uuid, m[1].uuid)), registered)
        assertFalse("kept awake after it was sent", ShadowPowerManager.getLatestWakeLock().isHeld)
    }

    @Test
    fun `swiping the countdown away is an undo`() {
        picker()
        pickTwo()

        compose.onNodeWithText("Undo").performTouchInput { swipeRight(endX = 2_000f, durationMillis = 100) }
        pass(10_000)
        compose.onNodeWithText("Undo").assertDoesNotExist()
        assertEquals(emptyList<List<String>>(), registered)
    }

    @Test
    fun `a double tap doesn't press the button that takes the first one's place`() {
        picker()
        compose.onNodeWithText("Deselect all").performClick()
        compose.onNodeWithText("Switch").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Undo").performClick()
        pass(500)
        compose.onNodeWithText("Undo").assertIsDisplayed().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Switch").performClick()
        pass(10_000)
        assertEquals(emptyList<List<String>>(), registered)
    }

    @Test
    fun `someone who needs longer to act gets longer`() {
        patience = 10_000
        picker()
        pickTwo()
        pass(9_000)
        assertEquals(emptyList<List<String>>(), registered)
        pass(1_000)
        assertEquals(1, registered.size)
    }

    @Test
    fun `with nobody picked, it switches out`() {
        picker()

        compose.onNodeWithText("Deselect all").performClick()
        compose.onNodeWithText("Switch").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Switching out").assertIsDisplayed()
        pass(5_100)

        assertEquals(listOf(emptyList<String>()), registered)
    }

    @Test
    fun `a switch that didn't get through says who it was to, and can be sent again`() {
        offline = true
        picker()
        pickTwo()
        // As the countdown fades out, too.
        compose.mainClock.autoAdvance = false
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(5_100))
        compose.onNodeWithText("Switching to").assertExists()
        repeat(20) {
            compose.mainClock.advanceTimeByFrame()
            compose.onNodeWithText("Switching out").assertDoesNotExist()
        }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()

        compose.onNodeWithText("Not logged yet").assertIsDisplayed()
        assertArrayEquals(longArrayOf(0, 150, 100, 150, 100, 150), felt.pattern)
        compose.onNodeWithText("${m[2].name}, ${m[1].name}", substring = true).assertExists()
        offline = false
        compose.onNodeWithText("Retry").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(listOf(listOf(m[2].uuid, m[1].uuid)), registered)
    }

    @Test
    fun `history leaves out the current switch`() {
        show { HistoryScreen(repository = PluralKitRepository(client), onSignOut = {}) }

        compose.onNodeWithText("Bea").assertIsDisplayed()
        compose.onNodeWithText("45m ago").assertDoesNotExist()
    }

    @Test
    fun `history rows can't be tapped, so nothing switches by accident`() {
        show { HistoryScreen(repository = PluralKitRepository(client), onSignOut = {}) }

        compose.onNodeWithText("Bea").assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnClick))
        compose.onNodeWithText("3h ago").assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnClick))
        compose.onNodeWithText("Bea").performClick()
        compose.waitForIdle()
        assertTrue(registered.isEmpty())
    }

    private fun home() {
        show {
            FrontersScreen(
                repository = PluralKitRepository(client),
                settingsStore = InMemorySettingsStore(),
                onChangeFronter = { events += "change" },
                onOpenHistory = { events += "history" },
                onSignOut = { events += "signout" },
            )
        }
        pass(500)
    }

    @Test
    fun `home opens the picker and history, with switch in view wherever it's scrolled`() {
        home()

        val button = compose.onNodeWithText("Switch").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(compose.onNodeWithText(m[0].name).getUnclippedBoundsInRoot().bottom <= button.top)
        compose.onNodeWithText("Switch").performClick()

        compose.onNode(hasScrollAction()).performTouchInput { repeat(4) { swipeUp() } }
        compose.waitForIdle()
        assertEquals(button, compose.onNodeWithText("Switch").getUnclippedBoundsInRoot())
        val history = compose.onNodeWithText("Recent switches")
        assertTrue("clear of the button", history.getUnclippedBoundsInRoot().bottom <= button.top)
        history.performClick()
        assertEquals(listOf("change", "history"), events)
    }

    private var asked by mutableStateOf(true)

    /** The app, with the picker asked for from the tile. */
    private fun appFromTile() {
        val repository = PluralKitRepository(client)
        show { DimmingApp { PluralWareApp(repository, InMemorySettingsStore(AppSettings(RefreshInterval.entries.first { it.seconds > 0 })), onSignOut = {}, pickerAsked = asked, onPickerOpened = { asked = false }) } }
        pass(500)
    }

    private fun screen(action: String) {
        shadowOf(context.getSystemService(PowerManager::class.java)).turnScreenOn(action == Intent.ACTION_SCREEN_ON)
        context.sendBroadcast(Intent(action))
        pass(0)
    }

    /** Whether the amber button is drawn, whatever the screen's semantics say. */
    private fun drawsApp(): Boolean {
        val view = compose.activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread { view.draw(Canvas(bitmap)) }
        val pixels = IntArray(view.width * view.height)
        bitmap.getPixels(pixels, 0, view.width, 0, 0, view.width, view.height)
        return PluralWareTokens.Amber.toArgb() in pixels
    }

    @Test
    fun `started with the wrist down, it shows no name until it's raised`() {
        shadowOf(context.getSystemService(PowerManager::class.java)).turnScreenOn(false)
        asked = false
        appFromTile()
        assertNoNames()
        screen(Intent.ACTION_SCREEN_ON)
        compose.onNodeWithText(m[0].name).assertIsDisplayed()
    }

    private fun assertNoNames() {
        for (member in m) compose.onAllNodesWithText(member.name, substring = true).assertCountEquals(0)
        compose.onAllNodesWithText("PluralWare").onFirst().assertIsDisplayed()
    }

    @Test
    fun `with the wrist down no screen shows a name, and it's as it was when raised`() {
        appFromTile()
        compose.onNodeWithText("Deselect all").performClick()
        screen(Intent.ACTION_SCREEN_OFF)
        assertNoNames()
        screen(Intent.ACTION_SCREEN_ON)
        row(m[0]).assertIsOff()

        pickTwo()
        compose.onNodeWithText("${m[2].name}, ${m[1].name}", substring = true).assertIsDisplayed()
        // As the countdown closes, too.
        compose.mainClock.autoAdvance = false
        context.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
        shadowOf(Looper.getMainLooper()).idle()
        repeat(2) { compose.mainClock.advanceTimeByFrame() }
        repeat(20) {
            assertNoNames()
            compose.mainClock.advanceTimeByFrame()
        }
    }

    @Test
    fun `home refreshes when the wrist is raised, and not while it's down`() {
        asked = false
        appFromTile()
        val before = fetches
        assertTrue(drawsApp())
        screen(Intent.ACTION_SCREEN_OFF)
        assertFalse(drawsApp())
        pass(120_000)
        assertEquals(before, fetches)
        assertNoNames()

        screen(Intent.ACTION_SCREEN_ON)
        assertEquals(before + 1, fetches)
        compose.onNodeWithText(m[0].name).assertIsDisplayed()
    }

    @Test
    fun `asked for during a switch, the picker finishes it and starts over with who's fronting`() {
        appFromTile()
        answer = CompletableDeferred()
        pickTwo()
        pass(5_000)
        asked = true
        pass(500)
        compose.onNodeWithText("Saving…").assertIsDisplayed()

        answer!!.complete(Unit)
        pass(500)
        assertFalse(asked)
        pass(3_000)
        compose.onNodeWithText("Switch").assertIsDisplayed()
        compose.onNodeWithText("Who's fronting?").assertExists()
    }

    @Test
    fun `asked for during a switch that's then left, the picker still opens the next time`() {
        appFromTile()
        answer = CompletableDeferred()
        pickTwo()
        pass(5_000)
        asked = true
        pass(500)
        compose.onNodeWithText("Saving…").assertIsDisplayed()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        pass(1_000)
        compose.onNodeWithText("Who's fronting?").assertDoesNotExist()
        answer!!.complete(Unit)
        pass(3_000)

        asked = true
        pass(1_000)

        compose.onNodeWithText("Who's fronting?").assertExists()
    }

    @Test
    fun `a switch PluralKit was too busy for says so, and who it was to`() {
        picker()
        pickTwo()
        failure = PluralKitHttpException(429, "")
        pass(5_500)

        compose.onNodeWithText("Not logged yet").assertIsDisplayed()
        compose.onNodeWithText("PluralKit is busy", substring = true).assertExists()
        compose.onNodeWithText("${m[2].name}, ${m[1].name}", substring = true).assertExists()
    }

    @Test
    fun `asked for after a switch that didn't get through, the picker still says so`() {
        appFromTile()
        offline = true
        pickTwo()
        pass(5_500)
        asked = true
        pass(500)
        assertFalse(asked)
        compose.onNodeWithText("Not logged yet").assertIsDisplayed()
    }

    @Test
    fun `asked for from the tile, the picker opens over home from anywhere, and only once`() {
        appFromTile()
        compose.onNodeWithText("Who's fronting?").assertExists()
        assertFalse(asked)

        // Asked again, it starts over: who's fronting may have changed since.
        compose.onNodeWithText("Deselect all").performClick()
        row(m[0]).assertIsOff()
        asked = true
        pass(500)
        row(m[0]).assertIsOn()

        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        pass(500)
        compose.onNodeWithText("Fronting now").assertIsDisplayed()

        scrollTo("Recent switches")
        compose.onNode(hasScrollAction()).performTouchInput { swipeUp() }
        compose.waitForIdle()
        compose.onNodeWithText("Recent switches").performClick()
        pass(500)
        asked = true
        pass(500)
        compose.onNodeWithText("Who's fronting?").assertExists()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        pass(500)
        compose.onNodeWithText("Fronting now").assertExists()
    }

    @Test
    fun `switch takes a tap while the list is still moving`() {
        current = current.copy(members = m)
        home()
        compose.mainClock.autoAdvance = false
        compose.onNode(hasScrollAction()).performTouchInput { swipeUp(durationMillis = 60) }
        val rows = { m.map { compose.onAllNodesWithText(it.name).fetchSemanticsNodes().firstOrNull()?.positionInRoot } }
        repeat(3) { compose.mainClock.advanceTimeByFrame() }
        val before = rows()
        compose.mainClock.advanceTimeByFrame()
        assertNotEquals("still moving", before, rows())

        compose.onNodeWithText("Switch").performClick()
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals(listOf("change"), events)
    }

    @Test
    fun `each fronter's row says how long they've fronted, however long their pronouns`() {
        current = current.copy(members = listOf(m[0].copy(pronouns = "she/her or they/them, whichever comes first"), m[3].copy(pronouns = null)))
        history = listOf(current, Switch("before", now.minus(3, ChronoUnit.HOURS), listOf(m[3])))
        home()

        for ((member, duration) in listOf(m[0] to " · 45m", m[3] to "3h")) {
            scrollTo(member.name)
            val row = compose.onNodeWithText(member.name).assert(hasContentDescription("fronting for", substring = true)).getUnclippedBoundsInRoot()
            val layouts = mutableListOf<TextLayoutResult>()
            val text = compose.onNodeWithText(duration, useUnmergedTree = true)
            text.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            assertFalse(duration, layouts.single().hasVisualOverflow)
            assertTrue(duration, text.getUnclippedBoundsInRoot().right <= row.right)
        }
    }

    @Test
    fun `a failed refresh keeps the fronters and says so, until one works`() {
        home()
        failure = IOException("Unable to resolve host")
        compose.onNodeWithContentDescription("Refresh").performClick()
        pass(0)
        compose.onNodeWithText("Couldn't refresh").assertIsDisplayed()
        compose.onNodeWithText(m[0].name).assertIsDisplayed()

        failure = null
        compose.onNodeWithContentDescription("Refresh").performClick()
        pass(0)
        compose.onNodeWithText("Couldn't refresh").assertDoesNotExist()
        compose.onNodeWithText("Fronting now").assertIsDisplayed()
    }

    @Test
    fun `a rejected token offers sign-out instead of retry`() {
        failure = PluralKitHttpException(401, "Unauthorized")
        home()

        compose.onNodeWithText("Sign out").performClick()
        assertEquals(listOf("signout"), events)
    }

    @Test
    fun `a long name is shown whole, and one too long for that says it's cut`() {
        val names = listOf("Marigold Evergreen Thistle" to false, "Marigold Evergreen-Thistledown of the Old Garden" to true)
        var name by mutableStateOf("")
        show { MemberChip(m[0].copy(name = name, displayName = null), onClick = {}) }
        for ((long, cut) in names) {
            name = long
            compose.waitForIdle()
            val layouts = mutableListOf<TextLayoutResult>()
            val text = compose.onNodeWithText(long, useUnmergedTree = true)
            text.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            val last = layouts.single().run { isLineEllipsized(lineCount - 1) }

            assertEquals(long, 2, layouts.single().lineCount)
            assertEquals(long, cut, last)
            val row = compose.onNodeWithText(long).getUnclippedBoundsInRoot()
            val pronouns = compose.onNodeWithText(m[0].pronouns!!, useUnmergedTree = true).getUnclippedBoundsInRoot()
            assertTrue("all of it is inside the row", text.getUnclippedBoundsInRoot().top >= row.top && pronouns.bottom <= row.bottom)
        }
    }

    @Test
    fun `an error with large text can be read and retried on a small watch`() {
        show {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.5f)) {
                ErrorScreen(message = "Couldn't reach PluralKit. Check your connection and try again.", onRetry = { events += "retry" })
            }
        }

        compose.onNodeWithText("Something went wrong").assertIsDisplayed()
        assertTrue(compose.onNodeWithText("Something went wrong").getUnclippedBoundsInRoot().top >= 0.dp)
        compose.onNodeWithText("Retry").performScrollTo().assertIsDisplayed().performClick()

        assertEquals(listOf("retry"), events)
    }
}
