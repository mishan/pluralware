package org.foggyden.pluralware.shared.ui.viewmodel

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import java.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import org.foggyden.pluralware.shared.api.PluralKitClient
import org.foggyden.pluralware.shared.api.PluralKitHttpException
import org.foggyden.pluralware.shared.preview.PreviewData
import org.foggyden.pluralware.shared.repository.PluralKitRepository
import org.foggyden.pluralware.shared.settings.InMemorySettingsStore
import org.foggyden.pluralware.shared.settings.RefreshInterval
import org.foggyden.pluralware.shared.ui.state.UiState
import org.foggyden.pluralware.shared.util.MainDispatcherRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class FrontersViewModelTest {

    @get:Rule val mainDispatcher = MainDispatcherRule()

    private val client = mockk<PluralKitClient>().apply {
        coEvery { getRecentSwitches(any()) } returns PreviewData.historyRecent
    }
    private var now = 1_000_000L

    private fun viewModel() = FrontersViewModel(
        repository = PluralKitRepository(client),
        settingsStore = InMemorySettingsStore(),
        clock = { now },
    )

    @Test
    fun `a rejected token replaces stale content with a sign-out error`() = runTest {
        coEvery { client.getCurrentFronters() } returns PreviewData.currentSwitch
        val vm = viewModel()
        assertTrue(vm.state.value is UiState.Content)

        coEvery { client.getCurrentFronters() } throws PluralKitHttpException(401, "Unauthorized")
        vm.refresh()

        val state = vm.state.value
        assertTrue(state is UiState.Error)
        assertTrue((state as UiState.Error).unauthorized)
    }

    @Test
    fun `polling stops once the token is rejected`() = runTest {
        coEvery { client.getCurrentFronters() } throws PluralKitHttpException(401, "Unauthorized")
        val vm = viewModel() // fetch 1: rejected

        vm.poll()
        vm.poll()

        coVerify(exactly = 1) { client.getCurrentFronters() }
    }

    @Test
    fun `other refresh failures keep the stale content, and say so until one works`() = runTest {
        coEvery { client.getCurrentFronters() } returns PreviewData.currentSwitch
        val vm = viewModel()

        coEvery { client.getCurrentFronters() } throws PluralKitHttpException(502, "Bad Gateway")
        vm.refresh()

        val stale = (vm.state.value as UiState.Content).value
        assertEquals(PreviewData.currentSwitch, stale.switch)
        assertTrue(stale.refreshFailed)

        coEvery { client.getCurrentFronters() } returns PreviewData.currentSwitch
        vm.refresh()
        assertFalse((vm.state.value as UiState.Content).value.refreshFailed)
    }

    @Test
    fun `polling stands down for Retry-After after a 429`() = runTest {
        coEvery { client.getCurrentFronters() } returns PreviewData.currentSwitch
        val vm = viewModel() // fetch 1

        coEvery { client.getCurrentFronters() } throws
            PluralKitHttpException(429, "Too Many Requests", retryAfter = Duration.ofSeconds(30))
        vm.poll() // fetch 2: rate-limited

        now += 29_000
        vm.poll() // paused
        coVerify(exactly = 2) { client.getCurrentFronters() }

        now += 2_000
        vm.poll() // fetch 3: pause over
        coVerify(exactly = 3) { client.getCurrentFronters() }
    }

    @Test
    fun `a manual refresh ignores the rate-limit pause`() = runTest {
        coEvery { client.getCurrentFronters() } returns PreviewData.currentSwitch
        val vm = viewModel()
        coEvery { client.getCurrentFronters() } throws PluralKitHttpException(429, "Too Many Requests")
        vm.poll()

        vm.refresh()

        coVerify(exactly = 3) { client.getCurrentFronters() }
        assertEquals(PreviewData.currentSwitch, (vm.state.value as UiState.Content).value.switch)
    }

    @Test
    fun `loads the current switch with each fronter's streak`() = runTest {
        coEvery { client.getCurrentFronters() } returns PreviewData.currentSwitch

        val content = (viewModel().state.value as UiState.Content).value

        assertEquals(PreviewData.currentSwitch, content.switch)
        assertEquals(PreviewData.currentSwitch.members.map { it.uuid }.toSet(), content.streaks.keys)
        assertFalse(content.refreshing)
    }

    @Test
    fun `a system with no switches loads as empty content, not an error`() = runTest {
        coEvery { client.getCurrentFronters() } returns null

        val content = (viewModel().state.value as UiState.Content).value

        assertNull(content.switch)
        assertTrue(content.streaks.isEmpty())
    }

    @Test
    fun `history that won't load still shows the fronters`() = runTest {
        coEvery { client.getCurrentFronters() } returns PreviewData.currentSwitch
        coEvery { client.getRecentSwitches(any()) } throws java.io.IOException("offline")

        val content = (viewModel().state.value as UiState.Content).value

        assertEquals(PreviewData.currentSwitch, content.switch)
        content.streaks.values.forEach { assertEquals(PreviewData.currentSwitch.timestamp, it.since) }
    }

    @Test
    fun `a first load that fails shows an error, and retry recovers`() = runTest {
        coEvery { client.getCurrentFronters() } throws java.io.IOException("Unable to resolve host \"api.pluralkit.me\"")
        val vm = viewModel()
        assertEquals(
            UiState.Error("Couldn't reach PluralKit. Check your connection and try again."),
            vm.state.value,
        )

        coEvery { client.getCurrentFronters() } returns PreviewData.currentSwitch
        vm.load()

        assertTrue(vm.state.value is UiState.Content)
    }

    @Test
    fun `an error is worded for a person`() = runTest {
        for ((error, words) in listOf(
            PluralKitHttpException(502, "Bad Gateway") to "PluralKit is having trouble. Try again in a minute.",
            PluralKitHttpException(403, "System is private.") to "System is private.",
            PluralKitHttpException(403, "") to "Couldn't load fronters",
            IllegalArgumentException("Unexpected JSON token at offset 0") to "Couldn't load fronters",
        )) {
            coEvery { client.getCurrentFronters() } throws error
            assertEquals(UiState.Error(words), viewModel().state.value)
        }
    }

    @Test
    fun `a switch registered elsewhere in the app reloads the screen`() = runTest {
        coEvery { client.getCurrentFronters() } returns PreviewData.currentSwitch
        val repository = PluralKitRepository(client)
        val vm = FrontersViewModel(repository, InMemorySettingsStore(), clock = { now })
        coEvery { client.registerSwitch(any()) } returns PreviewData.switchOut
        coEvery { client.getCurrentFronters() } returns PreviewData.switchOut

        repository.registerSwitch(emptyList())

        assertEquals(PreviewData.switchOut, (vm.state.value as UiState.Content).value.switch)
        coVerify(exactly = 2) { client.getCurrentFronters() }
    }

    @Test
    fun `a moved switch reloads the screen though its uuid is the same`() = runTest {
        coEvery { client.getCurrentFronters() } returns PreviewData.currentSwitch
        val repository = PluralKitRepository(client)
        val vm = FrontersViewModel(repository, InMemorySettingsStore(), clock = { now })
        val moved = PreviewData.currentSwitch.copy(timestamp = PreviewData.currentSwitch.timestamp.minusSeconds(600))
        coEvery { client.getCurrentFronters() } returns moved

        repository.refreshFronters()

        assertEquals(moved, (vm.state.value as UiState.Content).value.switch)
    }

    @Test
    fun `an edit to the current switch's members reloads the screen though the switch is the same`() = runTest {
        val current = PreviewData.currentSwitch
        val first = current.members.first()
        val edits = listOf(
            "renamed" to current.copy(members = listOf(first.copy(name = "Renamed")) + current.members.drop(1)),
            "new pronouns" to current.copy(members = listOf(first.copy(pronouns = "xe/xem")) + current.members.drop(1)),
            "new color" to current.copy(members = listOf(first.copy(color = "123abc")) + current.members.drop(1)),
            "different members" to current.copy(members = PreviewData.members.takeLast(1)),
        )
        for ((what, edited) in edits) {
            coEvery { client.getCurrentFronters() } returns current
            val repository = PluralKitRepository(client)
            val vm = FrontersViewModel(repository, InMemorySettingsStore(), clock = { now })
            assertEquals(what, current, (vm.state.value as UiState.Content).value.switch)
            coEvery { client.getCurrentFronters() } returns edited

            repository.refreshFronters()

            assertEquals(what, edited, (vm.state.value as UiState.Content).value.switch)
        }
    }

    @Test
    fun `a change that arrives while the screen is loading isn't missed`() = runTest {
        val current = PreviewData.currentSwitch
        val edited = current.copy(members = PreviewData.members.takeLast(1))
        coEvery { client.getCurrentFronters() } returns current
        val repository = PluralKitRepository(client)
        val vm = FrontersViewModel(repository, InMemorySettingsStore(), clock = { now })
        val historyHeld = CompletableDeferred<Unit>()
        coEvery { client.getRecentSwitches(any()) } coAnswers { historyHeld.await(); PreviewData.historyRecent }
        vm.refresh()

        // The screen has the front and is waiting on history when an edit lands.
        coEvery { client.getCurrentFronters() } returns edited
        repository.refreshFronters()
        coEvery { client.getRecentSwitches(any()) } returns PreviewData.historyRecent
        historyHeld.complete(Unit)

        assertEquals(edited, (vm.state.value as UiState.Content).value.switch)
    }

    @Test
    fun `a change that arrives while a refresh fails isn't missed`() = runTest {
        val current = PreviewData.currentSwitch
        val edited = current.copy(members = PreviewData.members.takeLast(1))
        coEvery { client.getCurrentFronters() } returns current
        val repository = PluralKitRepository(client)
        val vm = FrontersViewModel(repository, InMemorySettingsStore(), clock = { now })
        val held = CompletableDeferred<Unit>()
        var calls = 0
        coEvery { client.getCurrentFronters() } coAnswers {
            when (calls++) {
                0 -> { held.await(); throw java.io.IOException("Network unreachable") }
                else -> edited
            }
        }
        vm.refresh()

        // The screen's refresh is out, and will fail, when an edit lands.
        repository.refreshFronters()
        held.complete(Unit)

        assertEquals(edited, (vm.state.value as UiState.Content).value.switch)
    }

    @Test
    fun `someone joining just before the network goes doesn't restart how long the others have fronted`() = runTest {
        val alone = PreviewData.currentSwitch.copy(members = PreviewData.members.take(1))
        val joined = alone.copy(uuid = "joined", members = PreviewData.members.take(2), timestamp = alone.timestamp.plusSeconds(60))
        coEvery { client.getCurrentFronters() } returns alone
        coEvery { client.registerSwitch(any()) } returns joined
        val repository = PluralKitRepository(client)
        val vm = FrontersViewModel(repository, InMemorySettingsStore(), clock = { now })
        coEvery { client.getCurrentFronters() } throws java.io.IOException("Network unreachable")

        repository.registerSwitch(joined.members.map { it.uuid })

        val shown = (vm.state.value as UiState.Content).value
        assertEquals(joined, shown.switch)
        assertEquals(listOf(alone.timestamp, joined.timestamp), joined.members.map { shown.streaks.getValue(it.uuid).since })
    }

    @Test
    fun `a switch made just before the network goes is shown, and asked about once`() = runTest {
        coEvery { client.getCurrentFronters() } returns PreviewData.currentSwitch
        val repository = PluralKitRepository(client)
        val vm = FrontersViewModel(repository, InMemorySettingsStore(), clock = { now })
        coEvery { client.registerSwitch(any()) } returns PreviewData.switchOut
        var asked = 0
        coEvery { client.getCurrentFronters() } coAnswers {
            // Works in the end, or a loop would never let the test finish.
            if (++asked < 50) throw java.io.IOException("Network unreachable") else PreviewData.switchOut
        }

        repository.registerSwitch(emptyList())

        assertEquals(1, asked)
        assertEquals(PreviewData.switchOut, (vm.state.value as UiState.Content).value.switch)
    }

    @Test
    fun `its own refresh doesn't trigger another`() = runTest {
        coEvery { client.getCurrentFronters() } returns PreviewData.currentSwitch
        val vm = viewModel()

        vm.refresh()

        coVerify(exactly = 2) { client.getCurrentFronters() }
    }

    @Test
    fun `the refresh interval follows the settings`() = runTest {
        coEvery { client.getCurrentFronters() } returns PreviewData.currentSwitch
        val settings = InMemorySettingsStore()
        val vm = FrontersViewModel(PluralKitRepository(client), settings, clock = { now })

        settings.setRefreshInterval(RefreshInterval.MIN_5)

        assertEquals(RefreshInterval.MIN_5.seconds, vm.refreshIntervalSeconds.value)
    }
}
