package org.foggyden.pluralware.mobile.widget

import android.content.Context
import android.content.Intent
import androidx.glance.action.actionParametersOf
import androidx.test.core.app.ApplicationProvider
import androidx.glance.appwidget.testing.unit.runGlanceAppWidgetUnitTest
import androidx.glance.appwidget.testing.unit.assertHasStartActivityClickAction
import androidx.glance.appwidget.testing.unit.hasStartActivityClickAction
import androidx.glance.testing.unit.hasAnyDescendant
import androidx.glance.testing.unit.hasContentDescriptionEqualTo
import androidx.glance.testing.unit.hasText
import androidx.glance.testing.unit.hasTextEqualTo
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import org.foggyden.pluralware.mobile.MainActivity
import org.foggyden.pluralware.shared.fronter.FronterDisplay
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class FronterWidgetContentTest {

    private val zone = ZoneId.of("America/Los_Angeles")
    private val clock = Clock.fixed(Instant.parse("2026-11-17T23:00:00Z"), zone) // 3:00 PM there
    private val alex = FronterDisplay(
        title = "Fronter",
        text = "Fronting: Alex",
        description = "Current fronter: Alex",
        since = Instant.parse("2026-11-17T22:04:00Z"),
        names = listOf("Alex"),
    )
    private val small = DpSize(180.dp, 70.dp)
    private val wide = DpSize(320.dp, 70.dp)

    private val locale = Locale.getDefault()

    @Before
    fun usLocale() = Locale.setDefault(Locale.US)

    @After
    fun restoreLocale() = Locale.setDefault(locale)

    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun `shows who's fronting and since what time, and opens the app`() = runGlanceAppWidgetUnitTest {
        setContext(context)
        provideComposable { FronterWidgetContent(alex, clock, small) }

        onNode(hasTextEqualTo("Alex")).assertExists()
        onNode(hasText("Fronting")).assertDoesNotExist()
        onNode(hasText("since 2:04")).assertExists()
        onNode(hasTextEqualTo("Fronter")).assertDoesNotExist()
        onNode(hasContentDescriptionEqualTo("Current fronter: Alex")).assertHasStartActivityClickAction(openApp(context))
    }

    @Test
    fun `a taller widget names more fronters, counting the rest`() = runGlanceAppWidgetUnitTest {
        setContext(context)
        val crew = listOf("Alex", "Bea", "Cam", "Dani", "Eli", "Fen", "Gus", "Hal", "Ivy", "Jo", "Kai", "Lu")
        val many = alex.copy(text = "Fronting: Alex, Bea +10", names = crew)
        val lines = { height: Int -> fitNames(crew, WidgetRoom(width = 156.dp, height = height.dp, fontScale = 1f)).lines }

        provideComposable { FronterWidgetContent(many, clock, DpSize(180.dp, 200.dp)) }

        assertEquals(listOf("Alex, Bea, Cam +9"), lines(22))
        assertEquals(crew, lines(150).joinToString(" ").split(", ", ",", " ").filter { it.isNotEmpty() })
        onNode(hasText("Lu")).assertExists()
    }

    @Test
    fun `nobody fronting shows the line as it is`() = runGlanceAppWidgetUnitTest {
        setContext(context)
        provideComposable { FronterWidgetContent(alex.copy(text = "Switched out", names = emptyList()), clock, small) }

        onNode(hasTextEqualTo("Switched out")).assertExists()
    }

    @Test
    fun `a switch from an earlier day shows its date`() = runGlanceAppWidgetUnitTest {
        setContext(context)
        provideComposable { FronterWidgetContent(alex.copy(since = Instant.parse("2026-11-14T22:04:00Z")), clock, small) }

        onNode(hasTextEqualTo("since Nov 14, 2026")).assertExists()
    }

    private val switchButton = hasAnyDescendant(hasContentDescriptionEqualTo("Switch fronters"))

    @Test
    fun `the Switch button opens the picker`() = runGlanceAppWidgetUnitTest {
        setContext(context)
        provideComposable { FronterWidgetContent(alex, clock, small) }

        // The whole widget opens the app too; this is the node that also holds the icon.
        onNode(switchButton and hasStartActivityClickAction(openApp(context), actionParametersOf(SCREEN to MainActivity.SCREEN_PICK)))
            .assertExists()
    }

    @Test
    fun `signed out, there's no Switch button`() = runGlanceAppWidgetUnitTest {
        setContext(context)
        provideComposable { FronterWidgetContent(PHONE_WORDING.setup, clock, wide) }

        onNode(hasContentDescriptionEqualTo("Switch fronters")).assertDoesNotExist()
    }

    @Test
    fun `the Switch button leaves the names the widget's whole width`() = runGlanceAppWidgetUnitTest {
        setContext(context)
        val crew = listOf("Alex", "Bea", "Cam", "Dani", "Eli", "Fen", "Gus", "Hal", "Ivy", "Jo", "Kai", "Lu")
        provideComposable { FronterWidgetContent(alex.copy(text = "Fronting: Alex, Bea +10", names = crew), clock, wide) }

        onNode(hasText("Fen")).assertExists()
    }

    @Test
    fun `a last known line says so`() = runGlanceAppWidgetUnitTest {
        setContext(context)
        provideComposable { FronterWidgetContent(alex.copy(title = "Last known"), clock, small) }

        onNode(hasTextEqualTo("Last known")).assertExists()
    }

    @Test
    fun `a tap brings the open app forward as it was, rather than another copy`() {
        val flags = openApp(context).flags
        val wanted = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        assertEquals(wanted, flags and wanted)
    }
}
