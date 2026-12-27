package org.foggyden.pluralware.mobile

import android.content.ComponentName
import android.content.Context
import android.view.ContextThemeWrapper
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class MainActivityTest {
    private fun themed(): Context {
        val app = RuntimeEnvironment.getApplication()
        val info = app.packageManager.getActivityInfo(ComponentName(app, MainActivity::class.java), 0)
        return ContextThemeWrapper(app, info.themeResource)
    }

    private fun Context.flag(attr: Int) = obtainStyledAttributes(intArrayOf(attr)).use { it.getBoolean(0, false) }

    @Test
    fun `Android adds no title bar above the app's own, and starts light by day`() {
        assertEquals(false, themed().flag(android.R.attr.windowActionBar))
        assertEquals(true, themed().flag(android.R.attr.isLightTheme))
    }

    @Test
    @Config(qualifiers = "+night")
    fun `Android adds no title bar above the app's own, and starts dark by night`() {
        assertEquals(false, themed().flag(android.R.attr.windowActionBar))
        assertEquals(false, themed().flag(android.R.attr.isLightTheme))
    }
}
