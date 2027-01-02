package org.foggyden.pluralware.shared.ui.viewmodel

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.foggyden.pluralware.shared.FlakyClient
import org.foggyden.pluralware.shared.api.PluralKitClient
import org.foggyden.pluralware.shared.api.PluralKitHttpException
import org.foggyden.pluralware.shared.model.Switch
import org.foggyden.pluralware.shared.preview.PreviewData
import org.foggyden.pluralware.shared.repository.PluralKitRepository
import org.foggyden.pluralware.shared.ui.state.MemberGroup
import org.foggyden.pluralware.shared.ui.state.UiState
import org.foggyden.pluralware.shared.util.MainDispatcherRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class PickerViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val client = mockk<PluralKitClient>().apply {
        coEvery { getOwnMembers() } returns PreviewData.members
        coEvery { getCurrentFronters() } returns PreviewData.currentSwitch
        coEvery { forgetMembers() } returns Unit
    }
    private val repository = PluralKitRepository(client)

    private fun viewModel() = PickerViewModel(repository = repository, confirmationLingerMillis = 0)

    @Test
    fun `members edited elsewhere while the picker is open show, and the selection stays`() = runTest {
        val vm = viewModel()
        val chosen = vm.pickSomeoneElse()
        val renamed = PreviewData.members.map { if (it.uuid == chosen) it.copy(name = "Renamed") else it }
        coEvery { client.getOwnMembers() } returns renamed

        repository.forgetMembers()

        assertEquals(renamed, (vm.state.value.members as UiState.Content).value)
        assertTrue(chosen in vm.state.value.selectedUuids)
    }

    @Test
    fun `a member deleted while the picker is open leaves the selection`() = runTest {
        val vm = viewModel()
        val chosen = vm.pickSomeoneElse()
        coEvery { client.getOwnMembers() } returns PreviewData.members.filter { it.uuid != chosen }

        repository.forgetMembers()

        assertTrue(chosen !in vm.state.value.selectedUuids)
    }

    @Test
    fun `a switch to a member deleted before it's sent goes back to the picker`() = runTest {
        val vm = viewModel()
        val chosen = vm.pickSomeoneElse()
        vm.submitSelection(undoMillis = 5_000)
        assertTrue(vm.state.value.canUndo)
        coEvery { client.getOwnMembers() } returns PreviewData.members.filter { it.uuid != chosen }

        repository.forgetMembers()
        advanceUntilIdle()

        assertFalse(vm.state.value.canUndo)
        coVerify(exactly = 0) { client.registerSwitch(any()) }
    }

    @Test
    fun `a fronter the member list no longer has isn't selected when the picker opens`() = runTest {
        val gone = PreviewData.currentSwitch.members.first()
        coEvery { client.getOwnMembers() } returns PreviewData.members - gone

        val vm = viewModel()

        assertTrue(gone.uuid !in vm.state.value.selectedUuids)
    }

    /** Pick a member who isn't fronting, so submit() really registers a switch. */
    private fun PickerViewModel.pickSomeoneElse(): String {
        val fronting = PreviewData.currentSwitch.members.map { it.uuid }
        val other = PreviewData.members.first { it.uuid !in fronting }.uuid
        deselectAll()
        toggle(other)
        return other
    }

    @Test
    fun `a real switch is registered and becomes the current fronters`() = runTest {
        val vm = viewModel()
        val other = vm.pickSomeoneElse()
        val registered = Switch("new", Instant.now(), PreviewData.members.filter { it.uuid == other })
        coEvery { client.registerSwitch(listOf(other)) } returns registered

        vm.submitSelection()

        // currentFronters is what the home screen, complication and tile all follow.
        assertEquals(registered, repository.currentFronters.value)
        assertTrue(vm.state.value.confirmed)
    }

    @Test
    fun `resubmitting the current fronters finishes, but registers nothing and doesn't say it did`() = runTest {
        val vm = viewModel()
        val done = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.doneEvents.first() }

        vm.submitSelection()

        assertTrue(done.isCompleted)
        coVerify(exactly = 0) { client.registerSwitch(any()) }
        assertFalse(vm.state.value.confirmed)
    }

    @Test
    fun `a failed switch shows an error and leaves the fronters alone`() = runTest {
        val vm = viewModel()
        vm.pickSomeoneElse()
        coEvery { client.registerSwitch(any()) } throws PluralKitHttpException(500, "Oops")

        vm.submitSelection()

        assertTrue(vm.state.value.members is UiState.Error)
        assertFalse(vm.state.value.confirmed)
        assertEquals(PreviewData.currentSwitch, repository.currentFronters.value)
    }

    private val m = PreviewData.members

    @Test
    fun `opens with the current fronters selected, in front order`() = runTest {
        val vm = viewModel()

        assertEquals(PreviewData.currentSwitch.members.map { it.uuid }, vm.state.value.selectedUuids)
        assertTrue(vm.state.value.seeded)
        assertEquals(UiState.Content(m), vm.state.value.members)
    }

    private fun switchOf(vararg who: Int) = Switch("s${who.toList()}", Instant.EPOCH, who.map { m[it] })

    private fun PickerViewModel.order() = state.value.groups.mapValues { (_, all) -> all.map(m::indexOf) }

    @Test
    fun `lists who's fronting, then who was lately, newest first, then everyone else`() = runTest {
        coEvery { client.getRecentSwitches(any()) } returns listOf(PreviewData.currentSwitch, switchOf(), switchOf(4, 3), switchOf(1), switchOf(4))
        val vm = viewModel()
        val order = mapOf(MemberGroup.Fronting to listOf(0, 3), MemberGroup.Recent to listOf(4, 1), MemberGroup.Others to listOf(2, 5))
        assertEquals(order, vm.order())

        // Nothing moves while it's open, whoever is picked and whatever changes elsewhere.
        vm.pickSomeoneElse()
        coEvery { client.getRecentSwitches(any()) } returns listOf(switchOf(5))
        repository.forgetMembers()
        assertEquals(order, vm.order())
    }

    @Test
    fun `only a few are recent, so the rest stay where they always are`() = runTest {
        val many = (0..9).map { m[0].copy(id = "$it", uuid = "$it", name = "$it") }
        coEvery { client.getOwnMembers() } returns many
        coEvery { client.getCurrentFronters() } returns null
        coEvery { client.getRecentSwitches(any()) } returns listOf(Switch("s", Instant.EPOCH, many.reversed()))
        val groups = viewModel().state.value.groups.mapValues { (_, all) -> all.map { it.name } }
        assertEquals(mapOf(MemberGroup.Recent to listOf("9", "8", "7", "6", "5"), MemberGroup.Others to listOf("0", "1", "2", "3", "4")), groups)
    }

    @Test
    fun `without the recent switches the list still shows, after a moment at most`() = runTest {
        val order = mapOf(MemberGroup.Fronting to listOf(0, 3), MemberGroup.Others to listOf(1, 2, 4, 5))
        coEvery { client.getRecentSwitches(any()) } throws IOException("offline")
        assertEquals(order, viewModel().order())

        coEvery { client.getRecentSwitches(any()) } coAnswers { awaitCancellation() }
        val vm = viewModel()
        assertEquals(emptyMap<MemberGroup, List<Int>>(), vm.order())
        advanceTimeBy(1_001)
        assertEquals(order, vm.order())
    }

    @Test
    fun `recent switches are asked for once the members are known, or they'd be fetched twice`() = runTest {
        val loaded = CompletableDeferred<Unit>()
        coEvery { client.getOwnMembers() } coAnswers { loaded.await(); m }
        coEvery { client.getRecentSwitches(any()) } returns listOf(switchOf(1))
        val vm = viewModel()
        coVerify(exactly = 0) { client.getRecentSwitches(any()) }

        loaded.complete(Unit)
        assertEquals(listOf(1), vm.order()[MemberGroup.Recent])
    }

    @Test
    fun `changing an earlier switch lists who was in it first`() = runTest {
        coEvery { client.getRecentSwitches(any()) } returns listOf(PreviewData.currentSwitch)
        val vm = PickerViewModel(repository, editing = PickerViewModel.Editing("old", listOf(m[2].uuid)))
        assertEquals(mapOf(MemberGroup.Fronting to listOf(2), MemberGroup.Recent to listOf(0, 3), MemberGroup.Others to listOf(1, 4, 5)), vm.order())
    }

    @Test
    fun `toggling appends in tap order and removes without reordering the rest`() = runTest {
        val vm = viewModel()
        vm.deselectAll()

        vm.toggle(m[2].uuid)
        vm.toggle(m[0].uuid)
        vm.toggle(m[4].uuid)
        assertEquals(listOf(m[2].uuid, m[0].uuid, m[4].uuid), vm.state.value.selectedUuids)

        vm.toggle(m[0].uuid)
        assertEquals(listOf(m[2].uuid, m[4].uuid), vm.state.value.selectedUuids)
    }

    @Test
    fun `deselect all empties the selection`() = runTest {
        val vm = viewModel()

        vm.deselectAll()

        assertTrue(vm.state.value.selectedUuids.isEmpty())
    }

    @Test
    fun `confirming with nobody selected registers a switch-out`() = runTest {
        coEvery { client.registerSwitch(emptyList()) } returns PreviewData.switchOut
        val vm = viewModel()
        vm.deselectAll()

        vm.submitSelection()

        coVerify { client.registerSwitch(emptyList()) }
        assertEquals(PreviewData.switchOut, repository.currentFronters.value)
    }

    @Test
    fun `reordering the same fronters is a real switch`() = runTest {
        val reversed = PreviewData.currentSwitch.members.reversed()
        coEvery { client.registerSwitch(any()) } returns PreviewData.currentSwitch.copy(uuid = "r", members = reversed)
        val vm = viewModel()
        vm.deselectAll()
        reversed.forEach { vm.toggle(it.uuid) }

        vm.submitSelection()

        coVerify { client.registerSwitch(reversed.map { it.uuid }) }
    }

    @Test
    fun `while saving, a second confirm registers nothing more and the selection can't change`() = runTest {
        val answer = CompletableDeferred<Switch>()
        coEvery { client.registerSwitch(any()) } coAnswers { answer.await() }
        val vm = viewModel()
        val other = vm.pickSomeoneElse()

        vm.submitSelection()
        assertTrue(vm.state.value.submitting)
        vm.submitSelection()
        vm.toggle(m.first { it.uuid != other }.uuid)
        assertEquals(listOf(other), vm.state.value.selectedUuids)
        vm.deselectAll()
        assertEquals(listOf(other), vm.state.value.selectedUuids)
        answer.complete(PreviewData.switchOut)

        coVerify(exactly = 1) { client.registerSwitch(any()) }
        assertFalse(vm.state.value.submitting)
    }

    @Test
    fun `a finished switch tells the screen it's done`() = runTest {
        coEvery { client.registerSwitch(any()) } returns PreviewData.switchOut
        val vm = viewModel()
        vm.pickSomeoneElse()
        var done = 0
        val collector = launch(kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler)) {
            vm.doneEvents.collect { done++ }
        }

        vm.submitSelection()
        advanceUntilIdle()

        assertEquals(1, done)
        collector.cancel()
    }

    @Test
    fun `members that won't load show an error, and retry recovers`() = runTest {
        coEvery { client.getOwnMembers() } throws PluralKitHttpException(500, "Oops")
        val vm = viewModel()
        assertTrue(vm.state.value.members is UiState.Error)

        coEvery { client.getOwnMembers() } returns m
        vm.retry()

        assertEquals(UiState.Content(m), vm.state.value.members)
    }

    @Test
    fun `a rejected token offers sign-out`() = runTest {
        coEvery { client.getOwnMembers() } throws PluralKitHttpException(401, "Unauthorized")

        val error = viewModel().state.value.members as UiState.Error

        assertTrue(error.unauthorized)
    }

    @Test
    fun `until the current fronters load, nobody can be picked and nothing is registered`() = runTest {
        val answer = CompletableDeferred<Switch>()
        coEvery { client.getCurrentFronters() } coAnswers { answer.await() }
        val vm = viewModel()
        // A member edited meanwhile, on the other device say, loads the list again.
        for (reload in listOf<suspend () -> Unit>({}, { repository.forgetMembers() })) {
            reload()

            assertEquals(UiState.Loading, vm.state.value.members)
            vm.submitSelection()
            coVerify(exactly = 0) { client.registerSwitch(any()) }
            assertFalse(vm.state.value.confirmed)
        }

        answer.complete(PreviewData.currentSwitch)

        assertEquals(UiState.Content(m), vm.state.value.members)
        assertEquals(PreviewData.currentSwitch.members.map { it.uuid }, vm.state.value.selectedUuids)
    }

    @Test
    fun `current fronters that won't load show an error, and retry recovers`() = runTest {
        coEvery { client.getCurrentFronters() } throws IOException("offline")
        val vm = viewModel()

        assertTrue(vm.state.value.members is UiState.Error)
        vm.submitSelection()
        coVerify(exactly = 0) { client.registerSwitch(any()) }
        assertFalse(vm.state.value.confirmed)

        coEvery { client.getCurrentFronters() } returns PreviewData.currentSwitch
        vm.retry()

        assertEquals(UiState.Content(m), vm.state.value.members)
        assertEquals(PreviewData.currentSwitch.members.map { it.uuid }, vm.state.value.selectedUuids)
    }

    @Test
    fun `retry after a failed switch sends it again, showing the list while it does`() = runTest {
        val failures = listOf(
            IOException("offline"),
            PluralKitHttpException(500, "Oops"),
            PluralKitHttpException(429, "Slow down"),
        )
        for (failure in failures) {
            coEvery { client.getOwnMembers() } returns m
            val vm = viewModel()
            val other = vm.pickSomeoneElse()
            coEvery { client.registerSwitch(any()) } throws failure
            vm.submitSelection()
            assertTrue("$failure", vm.state.value.members is UiState.Error)
            val registered = Switch("new", Instant.now(), m.filter { it.uuid == other })
            val answer = CompletableDeferred<Switch>()
            coEvery { client.registerSwitch(listOf(other)) } coAnswers { answer.await() }

            coEvery { client.getOwnMembers() } coAnswers { awaitCancellation() }

            vm.retry()
            vm.retry()

            assertTrue("$failure", vm.state.value.submitting)
            assertEquals("$failure", UiState.Content(m), vm.state.value.members)
            answer.complete(registered)
            assertEquals("$failure", registered, repository.currentFronters.value)
            assertTrue("$failure", vm.state.value.confirmed)
        }
    }

    @Test
    fun `a failed switch keeps saying so when members change elsewhere`() = runTest {
        val vm = viewModel()
        vm.pickSomeoneElse()
        coEvery { client.registerSwitch(any()) } throws IOException("offline")
        vm.submitSelection()
        val failed = vm.state.value
        assertTrue(failed.members is UiState.Error)

        repository.forgetMembers()
        assertEquals(failed, vm.state.value)

        coEvery { client.getOwnMembers() } throws PluralKitHttpException(500, "Oops")
        repository.forgetMembers()
        assertEquals(failed, vm.state.value)
    }

    @Test
    fun `retry after a switch PluralKit refused goes back to the list, since sending it again can't help`() = runTest {
        val vm = viewModel()
        val other = vm.pickSomeoneElse()
        coEvery { client.registerSwitch(any()) } throws PluralKitHttpException(404, "Member not found")
        vm.submitSelection()

        vm.retry()

        coVerify(exactly = 1) { client.registerSwitch(any()) }
        assertEquals(UiState.Content(m), vm.state.value.members)
        assertEquals(listOf(other), vm.state.value.selectedUuids)
    }

    @Test
    fun `reopened while a switch is still being saved, it waits and starts from that switch`() = runTest {
        val flaky = FlakyClient()
        val told = mutableListOf<Switch>()
        val repository = PluralKitRepository(flaky) { told += it }
        repository.refreshFronters()
        val who = listOf(flaky.pk.getOwnMembers().last().uuid)
        val hold = CompletableDeferred<Unit>()
        flaky.holdNextWrite = hold
        val left = launch(UnconfinedTestDispatcher(testScheduler)) { repository.registerSwitch(who) }
        left.cancel()

        val vm = PickerViewModel(repository, confirmationLingerMillis = 0)
        advanceUntilIdle()
        assertFalse("nothing to tap yet", vm.state.value.members is UiState.Content)
        hold.complete(Unit)
        advanceUntilIdle()

        assertEquals(who, vm.state.value.selectedUuids)
        assertEquals(who, told.single().members.map { it.uuid })
    }

    @Test
    fun `confirming a switch whose answer was lost tells friends, though it's already the front`() = runTest {
        val flaky = FlakyClient()
        val told = mutableListOf<Switch>()
        val repository = PluralKitRepository(flaky) { told += it }
        val who = listOf(flaky.pk.getOwnMembers().last().uuid)
        flaky.loseNextResponse = true
        repository.registerSwitch(who)
        assertEquals(emptyList<Switch>(), told)

        val vm = PickerViewModel(repository, confirmationLingerMillis = 0)
        advanceUntilIdle()
        assertEquals(who, vm.state.value.selectedUuids)
        vm.submitSelection()
        advanceUntilIdle()

        assertEquals(who, told.single().members.map { it.uuid })
    }

    /** Alex and Dani fronting, Bea picked instead, and the switch confirmed with five seconds to undo it. */
    private suspend fun TestScope.confirming(flaky: FlakyClient, told: MutableList<Switch>): Pair<PickerViewModel, List<String>> {
        val vm = PickerViewModel(PluralKitRepository(flaky) { told += it }, confirmationLingerMillis = 0)
        advanceUntilIdle()
        val who = listOf(flaky.pk.getOwnMembers().last().uuid)
        vm.deselectAll()
        vm.toggle(who.single())
        vm.submitSelection(undoMillis = 5_000)
        return vm to who
    }

    @Test
    fun `a switch that can be undone reaches nobody until the time is up, then is sent once`() = runTest {
        val flaky = FlakyClient()
        val told = mutableListOf<Switch>()
        val before = flaky.pk.getCurrentFronters()
        val (vm, who) = confirming(flaky, told)

        // Nothing can change what is about to be sent, or send it twice.
        vm.toggle(before!!.members.first().uuid)
        vm.deselectAll()
        vm.submitSelection(undoMillis = 5_000)
        advanceTimeBy(4_999)
        assertTrue(vm.state.value.canUndo)
        assertEquals(before, flaky.pk.getCurrentFronters())

        advanceUntilIdle()
        assertFalse(vm.state.value.canUndo)
        assertTrue(vm.state.value.confirmed)
        assertEquals(listOf(who), told.map { t -> t.members.map { it.uuid } })
    }

    @Test
    fun `the same switch made elsewhere before the time is up is what was asked for, not a failure`() = runTest {
        val flaky = FlakyClient()
        val told = mutableListOf<Switch>()
        val repository = PluralKitRepository(flaky) { told += it }
        val vm = PickerViewModel(repository, confirmationLingerMillis = 0)
        advanceUntilIdle()
        val done = mutableListOf<Unit>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.doneEvents.collect { done += it } }
        vm.deselectAll()
        vm.submitSelection(undoMillis = 5_000)
        flaky.pk.registerSwitch(emptyList())
        repository.refreshFronters()
        advanceUntilIdle()

        assertEquals(1, done.size)
        assertTrue(vm.state.value.members is UiState.Content)
        assertEquals(emptyList<Switch>(), told)
    }

    @Test
    fun `undo sends nothing, ever, and keeps what was picked to change and confirm again`() = runTest {
        val flaky = FlakyClient()
        val told = mutableListOf<Switch>()
        val before = flaky.pk.getCurrentFronters()
        val (vm, who) = confirming(flaky, told)

        vm.undo()
        advanceUntilIdle()
        assertEquals(before, flaky.pk.getCurrentFronters())
        assertEquals(who, vm.state.value.selectedUuids)
        assertFalse(vm.state.value.canUndo)

        val also = before!!.members.first().uuid
        vm.toggle(also)
        vm.submitSelection(undoMillis = 5_000)
        advanceUntilIdle()
        assertEquals(listOf(who + also), told.map { t -> t.members.map { it.uuid } })
    }

    @Test
    fun `looking away sends it at once, and only once, and never what was undone`() = runTest {
        for (undone in listOf(false, true)) {
            val flaky = FlakyClient()
            val told = mutableListOf<Switch>()
            val (vm, who) = confirming(flaky, told)
            if (undone) vm.undo()

            vm.sendPending()
            runCurrent()
            val sent = if (undone) emptyList() else listOf(who)
            assertEquals("undone: $undone", sent, told.map { t -> t.members.map { it.uuid } })

            vm.sendPending()
            advanceUntilIdle()
            assertEquals("undone: $undone", sent, told.map { t -> t.members.map { it.uuid } })
        }
    }

    @Test
    fun `a switch that got no answer says so, keeps who it was to, and is sent again without a wait`() = runTest {
        val flaky = FlakyClient()
        val told = mutableListOf<Switch>()
        val (vm, who) = confirming(flaky, told)
        val outcomes = mutableListOf<Boolean>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.outcomes.collect { outcomes += it } }
        flaky.refuseNextWrite = IOException("Network unreachable")
        advanceUntilIdle()

        assertEquals(listOf(false), outcomes)
        assertEquals(who, vm.state.value.unsent?.map { it.uuid })

        vm.retry()
        runCurrent()
        assertEquals(null, vm.state.value.unsent)
        assertEquals(listOf(who), told.map { t -> t.members.map { it.uuid } })
        assertEquals(listOf(false, true), outcomes)
    }

    @Test
    fun `confirming who's already fronting has nothing to undo`() = runTest {
        val vm = PickerViewModel(PluralKitRepository(FlakyClient()), confirmationLingerMillis = 0)
        advanceUntilIdle()
        vm.submitSelection(undoMillis = 5_000)
        assertFalse(vm.state.value.canUndo)
    }
}
