package org.foggyden.pluralware.wear

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.DataClient
import com.google.android.gms.wearable.DataItem
import com.google.android.gms.wearable.DataItemBuffer
import com.google.android.gms.wearable.DataMap
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.Wearable
import io.mockk.MockKStubScope
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.foggyden.pluralware.shared.api.PluralKitToken
import org.foggyden.pluralware.shared.fronter.FronterSource
import org.foggyden.pluralware.shared.handoff.SettingsHandoff
import org.foggyden.pluralware.shared.handoff.TokenHandoff
import org.foggyden.pluralware.shared.repository.EncryptedTokenStore
import org.foggyden.pluralware.shared.settings.LastFronter
import org.foggyden.pluralware.shared.settings.LastFronterStore
import org.foggyden.pluralware.shared.settings.LocalSettingsStore
import org.foggyden.pluralware.wear.complication.FronterSurfaces
import org.foggyden.pluralware.wear.complication.requestFronterComplicationUpdate
import org.foggyden.pluralware.wear.tile.requestFronterTileUpdate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** What the phone sends, through the real settings store, to what the complication and tile then say. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class ReceiveFromPhoneTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val token = PluralKitToken("abc")
    private val line = LastFronter("Fronting: Alex", "Current fronter: Alex", System.currentTimeMillis(), token.fingerprint, names = listOf("Alex"))
    private lateinit var settings: LocalSettingsStore

    /** Whether names were hidden each time the complication and tile were asked to update. */
    private val updates = mutableListOf<Boolean>()

    /** The settings items phones keep on the watch, or null if they can't be read. */
    private var kept: List<Pair<Uri, DataMapItem>>? = emptyList()

    @Before
    fun setUp() {
        mockkObject(FronterSurfaces, EncryptedTokenStore.Companion, LastFronterStore.Companion, LocalSettingsStore.Companion)
        mockkStatic(Wearable::class, DataMapItem::class)
        every { LocalSettingsStore.get(any()) } answers { settings }
        start()
        val update = { updates += settings.settingsFlow.value.hideNames }
        every { FronterSurfaces.onHideNamesChanged(any()) } answers { update() }
        coEvery { FronterSurfaces.onTokenChanged(any()) } answers { update() }
        every { EncryptedTokenStore.get(any()) } returns mockk {
            coEvery { setToken(any()) } just Runs
            // A PluralKitToken? is its bare String once compiled, which MockK doesn't know.
            @Suppress("UNCHECKED_CAST")
            (coEvery { getToken() } as MockKStubScope<Any?, Any?>) returns token.raw
        }
        every { LastFronterStore.get(any()) } returns mockk { coEvery { get() } returns line }
        val client = mockk<DataClient> {
            every { deleteDataItems(any()) } returns Tasks.forResult(1)
            every { getDataItems(any()) } answers { kept?.filter { it.first.path == firstArg<Uri>().path }?.let { Tasks.forResult(buffer(it)) } ?: Tasks.forException(IllegalStateException()) }
        }
        every { Wearable.getDataClient(any<Context>()) } returns client
    }

    @After
    fun tearDown() = unmockkAll()

    /** The app's process starts: the store is read from disk again. */
    private fun start() {
        settings = LocalSettingsStore::class.java.getDeclaredConstructor(Context::class.java)
            .apply { isAccessible = true }.newInstance(context)
    }

    private fun buffer(kept: List<Pair<Uri, DataMapItem>>): DataItemBuffer {
        val items = kept.map { (at, map) ->
            mockk<DataItem> { every { uri } returns at }.also { every { DataMapItem.fromDataItem(it) } returns map }
        }
        return mockk {
            every { iterator() } answers { items.toMutableList().iterator() }
            every { count } returns items.size
            every { release() } just Runs
        }
    }

    private fun item(path: String, fill: DataMap.() -> Unit) =
        Uri.parse("wear://phone$path") to mockk<DataMapItem> { every { dataMap } returns DataMap().apply(fill) }

    private fun settings(hide: Boolean) = item(SettingsHandoff.PATH) { putBoolean("hide_names", hide) }

    private suspend fun shown() = FronterSurfaces.source(context).current().text

    @Test
    fun `hiding or showing names updates the complication and tile, and the same again doesn't`() = runTest {
        for (hide in listOf(true, true, false)) receiveFromPhone(context, listOf(settings(hide)))
        assertEquals(listOf(true, false), updates)
    }

    @Test
    fun `a new token's fronters are asked for only once names are hidden`() = runTest {
        receiveFromPhone(context, listOf(item(TokenHandoff.PATH) { putString("token", "abc") }, settings(true)))
        assertEquals(listOf(true, true), updates)
    }

    @Test
    fun `names stay hidden when the app starts again`() = runTest {
        assertEquals("Fronting: Alex", shown())
        receiveFromPhone(context, listOf(settings(true)))
        assertEquals("1 fronting", shown())
        start()
        assertEquals("1 fronting", shown())
    }

    private val tooOldToSay = item(SettingsHandoff.PATH) { putInt("poll_seconds", 60) }

    @Test
    fun `what the phone said before this app could hear it counts, and names are hidden if in doubt`() = runTest {
        for ((items, text) in listOf(
            listOf(settings(false)) to "Fronting: Alex",
            listOf(settings(true)) to "1 fronting",
            // Another phone's may be there too, in any order.
            listOf(settings(true), settings(false)) to "1 fronting",
            listOf(settings(true), tooOldToSay) to "1 fronting",
            listOf(tooOldToSay) to "Fronting: Alex",
            emptyList<Pair<Uri, DataMapItem>>() to "Fronting: Alex",
            null to "1 fronting",
        )) {
            context.deleteSharedPreferences("pluralware_settings")
            start()
            kept = items
            assertEquals("${items?.map { it.second.dataMap }}", text, shown())
        }
    }

    @Test
    fun `a phone too old to say doesn't settle it`() = runTest {
        receiveFromPhone(context, listOf(tooOldToSay))
        kept = listOf(settings(true))
        assertEquals("1 fronting", shown())
    }

    @Test
    fun `what the phone last said isn't undone by an item left behind`() = runTest {
        receiveFromPhone(context, listOf(settings(true)))
        kept = listOf(settings(false))
        catchUpWithPhone(context)
        assertEquals("1 fronting", shown())
    }

    @Test
    fun `names hidden for want of an answer are back once the phone says so`() = runTest {
        kept = null
        assertEquals("1 fronting", shown())
        receiveFromPhone(context, listOf(settings(false)))
        assertEquals(listOf(false), updates)
        assertEquals("Fronting: Alex", shown())
    }

    @Test
    fun `hiding names isn't lost behind a phone too old to say`() = runTest {
        receiveFromPhone(context, listOf(settings(false)))
        receiveFromPhone(context, listOf(settings(true), tooOldToSay))
        assertEquals("1 fronting", shown())
    }

    @Test
    fun `a change is shown in a hurry, then asked for again without one`() = runTest {
        mockkStatic(::requestFronterComplicationUpdate, ::requestFronterTileUpdate)
        every { requestFronterComplicationUpdate(any()) } just Runs
        every { requestFronterTileUpdate(any()) } just Runs
        val source = mockk<FronterSource> { every { hurry() } just Runs }
        every { FronterSurfaces.source(any()) } returns source
        every { FronterSurfaces.onHideNamesChanged(any()) } answers { callOriginal() }
        val scope = FronterSurfaces.scope
        FronterSurfaces.scope = this
        try {
            FronterSurfaces.onHideNamesChanged(context)
        } finally {
            FronterSurfaces.scope = scope
        }
        fun asked(times: Int) = verify(exactly = times) {
            requestFronterComplicationUpdate(any())
            requestFronterTileUpdate(any())
        }
        verify { source.hurry() }
        asked(1)
        advanceTimeBy(FronterSource.HURRY_FOR_MILLIS - 1)
        asked(1)
        advanceUntilIdle()
        asked(2)
    }
}
