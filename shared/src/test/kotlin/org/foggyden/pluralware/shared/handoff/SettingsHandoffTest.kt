package org.foggyden.pluralware.shared.handoff

import com.google.android.gms.wearable.DataMap
import org.foggyden.pluralware.shared.settings.AppSettings
import org.foggyden.pluralware.shared.settings.RefreshInterval
import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsHandoffTest {

    @Test
    fun `settings arrive as they were sent`() {
        val sent = AppSettings(RefreshInterval.MIN_5, hideNames = true)
        assertEquals(sent, SettingsHandoff.read(DataMap().also { SettingsHandoff.write(sent, it) }))
    }

    @Test
    fun `a phone that sends less gets the defaults for the rest`() {
        assertEquals(AppSettings(), SettingsHandoff.read(DataMap()))
    }
}
