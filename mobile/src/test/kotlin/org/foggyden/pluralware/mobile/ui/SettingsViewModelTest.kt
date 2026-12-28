package org.foggyden.pluralware.mobile.ui

import io.mockk.coEvery
import io.mockk.mockk
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.foggyden.pluralware.mobile.watch.WatchLink
import org.foggyden.pluralware.mobile.watch.WatchState
import org.foggyden.pluralware.shared.api.PluralKitClient
import org.foggyden.pluralware.shared.api.PluralKitToken
import org.foggyden.pluralware.shared.model.SystemInfo
import org.foggyden.pluralware.shared.repository.InMemoryTokenStore
import org.foggyden.pluralware.shared.repository.PluralKitRepository
import org.foggyden.pluralware.shared.settings.InMemorySettingsStore
import org.foggyden.pluralware.shared.settings.RefreshInterval
import org.foggyden.pluralware.shared.settings.SettingsStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {

    private val dispatcher = UnconfinedTestDispatcher()
    private val system = SystemInfo("sys", "uuid-sys", "Sample", null)
    private val client = mockk<PluralKitClient>()
    private val settings = InMemorySettingsStore()
    private val tokens = InMemoryTokenStore(PluralKitToken("token"))
    private val sentTokens = mutableListOf<PluralKitToken>()
    private var settingsPushes = 0
    private var signOuts = 0

    private val watchLink = WatchLink(
        scope = CoroutineScope(dispatcher),
        connectedWatches = { listOf("Pixel Watch") },
        pushToken = { sentTokens += it },
        pushSettings = { settingsPushes++ },
        pushSignOut = {},
    )

    @Before fun setUp() = Dispatchers.setMain(dispatcher)

    @After fun tearDown() = Dispatchers.resetMain()

    private fun viewModel() = SettingsViewModel(
        repository = PluralKitRepository(client),
        settingsStore = settings,
        tokenStore = tokens,
        watchLink = watchLink,
        signOut = { signOuts++ },
        signingOut = MutableStateFlow(false),
    )

    @Test
    fun `shows who's signed in, and looks for a watch`() {
        coEvery { client.getOwnSystem() } returns system

        val vm = viewModel()

        assertEquals(system, vm.system.value)
        assertEquals(WatchState.Connected("Pixel Watch"), vm.watch.value)
    }

    @Test
    fun `an account PluralKit can't describe right now still shows as connected`() {
        coEvery { client.getOwnSystem() } throws java.io.IOException("offline")

        assertNull(viewModel().system.value)
    }

    @Test
    fun `hiding names is sent though the screen is left while it's saved`() {
        coEvery { client.getOwnSystem() } returns system
        val saving = CompletableDeferred<Unit>()
        val slow = object : SettingsStore by settings {
            override suspend fun setHideNames(hide: Boolean) = saving.await().also { settings.setHideNames(hide) }
        }
        val vm = SettingsViewModel(PluralKitRepository(client), slow, tokens, watchLink, {}, MutableStateFlow(false))
        vm.setHideNames(true)

        vm.viewModelScope.cancel()
        assertEquals(0, settingsPushes)
        saving.complete(Unit)

        assertEquals(1, settingsPushes)
    }

    @Test
    fun `hiding names is saved and sent to the watch`() {
        coEvery { client.getOwnSystem() } returns system

        viewModel().setHideNames(true)

        assertEquals(true, settings.settingsFlow.value.hideNames)
        assertEquals(1, settingsPushes)
    }

    @Test
    fun `a new refresh interval is saved and sent to the watch`() {
        coEvery { client.getOwnSystem() } returns system
        val vm = viewModel()

        vm.setRefreshInterval(RefreshInterval.MIN_5)

        assertEquals(RefreshInterval.MIN_5, settings.settingsFlow.value.refreshInterval)
        assertEquals(1, settingsPushes)
    }

    @Test
    fun `send to watch sends the stored token`() {
        coEvery { client.getOwnSystem() } returns system
        val vm = viewModel()

        vm.sendToWatch()

        assertEquals(listOf(PluralKitToken("token")), sentTokens)
        assertEquals(WatchState.Sent("Pixel Watch"), vm.watch.value)
    }

    @Test
    fun `disconnect signs out`() {
        coEvery { client.getOwnSystem() } returns system

        viewModel().disconnect()

        assertEquals(1, signOuts)
    }
}
