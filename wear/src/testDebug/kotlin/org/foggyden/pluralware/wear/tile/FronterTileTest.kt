package org.foggyden.pluralware.wear.tile

import android.app.Activity
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.foggyden.pluralware.shared.fronter.FronterDisplay
import org.foggyden.pluralware.shared.fronter.FronterSource
import org.foggyden.pluralware.wear.MainActivity
import org.foggyden.pluralware.wear.asksForPicker
import org.foggyden.pluralware.wear.complication.WATCH_WORDING
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class FronterTileTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val fronting = FronterDisplay("Fronter", "Fronting: Alex, Bea +1", "Current fronter: Alex, Bea, Cam")

    private fun View.all(): List<View> =
        listOf(this) + ((this as? ViewGroup)?.let { group -> (0 until group.childCount).flatMap { group.getChildAt(it).all() } }.orEmpty())

    private fun show(display: FronterDisplay) = tileView(activity, display, dp = 192)

    /** Taps [text], or what it's in, and returns whether that opened the app on the picker. */
    private fun View.tapOpensPicker(text: String): Boolean {
        val label = all().filterIsInstance<TextView>().single { it.text.toString() == text }
        generateSequence<View>(label) { it.parent as? View }.first { it.isClickable }.performClick()
        val opened = shadowOf(activity).nextStartedActivity
        assertEquals(MainActivity::class.java.name, opened.component?.className)
        return opened.asksForPicker()
    }

    @Test
    fun `the button does what the tile's state calls for`() {
        for ((display, button, picker) in listOf(
            Triple(fronting, "Switch", true),
            Triple(FronterSource.UNAVAILABLE, "Switch", true),
            Triple(WATCH_WORDING.setup, "Set up", false),
            Triple(WATCH_WORDING.signInAgain, "Reconnect", false),
        )) {
            assertEquals(button, picker, show(display).tapOpensPicker(button))
        }
    }

    @Test
    fun `brought back from recents, it doesn't ask for the picker again`() {
        val asking = Intent().putExtra(MainActivity.EXTRA_PICKER, true)
        assertEquals(true, asking.asksForPicker())
        assertEquals(false, asking.addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY).asksForPicker())
    }

    @Test
    fun `anywhere else opens the app, not the picker`() {
        assertEquals(false, show(fronting).tapOpensPicker(fronting.text))
        assertEquals(false, show(WATCH_WORDING.setup).tapOpensPicker("Not set up yet"))
    }
}
