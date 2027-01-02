package org.foggyden.pluralware.shared

import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.foggyden.pluralware.shared.api.PluralKitClient
import org.foggyden.pluralware.shared.api.PluralKitHttpException
import org.foggyden.pluralware.shared.mock.MockPluralKitClient
import org.foggyden.pluralware.shared.model.Member
import org.foggyden.pluralware.shared.model.MemberField
import org.foggyden.pluralware.shared.model.Switch
import org.foggyden.pluralware.shared.repository.Deletion
import org.foggyden.pluralware.shared.repository.PkResult
import org.foggyden.pluralware.shared.repository.PluralKitRepository
import org.foggyden.pluralware.shared.repository.SwitchTimeOutOfRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PluralKitRepositoryWritesTest {

    private val client = FlakyClient()
    private val corrected = mutableListOf<Switch?>()
    private val replaced = mutableListOf<Switch?>()
    private val registered = mutableListOf<Switch>()
    private val edited = mutableListOf<Pair<Member, Set<MemberField>>>()
    private val deleted = mutableListOf<String>()
    private val repository = PluralKitRepository(
        client,
        onFrontCorrected = { before, after ->
            replaced += before
            corrected += after
        },
        onMemberEdited = { member, fields -> edited += member to fields },
        onMemberDeleted = { deleted += it },
    ) { registered += it }

    private suspend fun members() = client.pk.getOwnMembers()
    private suspend fun history() = client.pk.getRecentSwitches(100)

    private fun PkResult<*>.isSuccess() = this is PkResult.Success

    // --- Members -------------------------------------------------------------------------------

    @Test
    fun `a member edit shows everywhere at once`() = runTest {
        repository.refreshFronters()
        val fronting = repository.currentFronters.value!!.members.first()
        val cachedBefore = (repository.refreshMembers() as PkResult.Success).value

        val result = repository.updateMember(fronting.uuid, mapOf(MemberField.Name to "Renamed"))

        assertEquals("Renamed", (result as PkResult.Success).value.name)
        assertEquals("Renamed", repository.currentFronters.value!!.members.first().name)
        assertEquals("Renamed", repository.loadedFronters.value!!.switch!!.members.first().name)
        val cachedAfter = (repository.refreshMembers() as PkResult.Success).value
        assertTrue("the member cache was dropped", cachedAfter !== cachedBefore)
        assertEquals("Renamed", cachedAfter.first { it.uuid == fronting.uuid }.name)
    }

    @Test
    fun `member edits that may have landed are counted, for screens that list members`() = runTest {
        val member = members().first()
        val counts = mutableListOf(repository.memberEdits.value)

        repository.updateMember(member.uuid, mapOf(MemberField.Name to "A"))
        counts += repository.memberEdits.value
        client.loseNextResponse = true
        repository.updateMember(member.uuid, mapOf(MemberField.Name to "B"))
        counts += repository.memberEdits.value
        repository.updateMember("no-such-member", mapOf(MemberField.Name to "C"))
        counts += repository.memberEdits.value

        assertEquals("landed, maybe landed, refused", listOf(0, 1, 2, 2), counts)
    }

    @Test
    fun `members changing anywhere is signalled, for screens that show them`() = runTest {
        val member = members().first()
        val seen = mutableListOf(repository.membersChanged.value)

        repository.updateMember(member.uuid, mapOf(MemberField.Name to "A"))
        seen += repository.membersChanged.value
        repository.updateMember("no-such-member", mapOf(MemberField.Name to "B"))
        seen += repository.membersChanged.value
        repository.forgetMembers()
        seen += repository.membersChanged.value

        assertEquals("edited here, refused, edited on the other device", listOf(0, 1, 1, 2), seen)
        assertEquals("only this device's edits are its own to tell", 1, repository.memberEdits.value)
    }

    @Test
    fun `a saved member edit is handed on as PluralKit has it, with its fields, a refused one isn't`() = runTest {
        val member = members().first()

        repository.updateMember(member.uuid, mapOf(MemberField.Name to "Renamed"))
        repository.updateMember("no-such-member", mapOf(MemberField.Name to "X"))

        assertEquals(listOf(member.copy(name = "Renamed") to setOf(MemberField.Name)), edited)
    }

    // --- Adding and deleting members ---------------------------------------------------------

    @Test
    fun `a new member shows everywhere members do, and touches no switch`() = runTest {
        val before = Triple(repository.memberEdits.value, repository.membersChanged.value, repository.switchesChanged.value)
        repository.refreshMembers()

        val made = (repository.createMember(" Gale ") as PkResult.Success).value

        assertEquals("Gale", made.name)
        assertTrue("the member cache was dropped", made in (repository.refreshMembers() as PkResult.Success).value)
        assertEquals(
            Triple(before.first + 1, before.second + 1, before.third),
            Triple(repository.memberEdits.value, repository.membersChanged.value, repository.switchesChanged.value),
        )
    }

    @Test
    fun `a create whose answer was lost is found landed, not mistaken for a member of that name already there`() =
        runTest {
            for (lost in listOf<Exception>(IOException("Connection reset"), PluralKitHttpException(502, "Bad Gateway"))) {
                val before = members()
                client.lostResponse = lost
                client.loseNextResponse = true

                val made = repository.createMember("Alex")

                val created = members() - before.toSet()
                assertEquals(lost.toString(), listOf(created.single()), listOf((made as PkResult.Success).value))
            }
        }

    @Test
    fun `when the check after a lost create fails too, a retry checks again rather than making a second`() = runTest {
        val before = members()
        client.loseNextResponse = true
        // The list fetched before sending comes; the one after the lost answer doesn't.
        client.failMemberFetchesAfterWrite = 1
        assertTrue(repository.createMember("Gale") is PkResult.Failure)
        client.failMemberFetchesAfterWrite = 0

        val retry = repository.createMember("Gale")

        assertEquals(listOf("Gale"), client.creates)
        assertEquals((members() - before.toSet()).single(), (retry as PkResult.Success).value)
    }

    @Test
    fun `a check that PluralKit turns away, after a lost create, isn't taken for it refusing the create`() = runTest {
        val before = members()
        client.loseNextResponse = true
        client.memberFetchError = PluralKitHttpException(429, "Too Many Requests")
        client.failMemberFetchesAfterWrite = 1
        assertTrue(repository.createMember("Gale") is PkResult.Failure)
        client.failMemberFetchesAfterWrite = 0

        val retry = repository.createMember("Gale")

        assertEquals(listOf("Gale"), client.creates)
        assertEquals((members() - before.toSet()).single(), (retry as PkResult.Success).value)
    }

    @Test
    fun `a create PluralKit refuses, or one that couldn't start, counts nothing`() = runTest {
        val counts = repository.memberEdits.value to repository.membersChanged.value

        repository.createMember("  ")
        client.memberFetchFailures = 1
        repository.createMember("Gale")

        assertEquals(counts, repository.memberEdits.value to repository.membersChanged.value)
        assertEquals("the refused one was sent; the other never was", listOf(""), client.creates)
    }

    @Test
    fun `a create keeps going, and keeps others of its name waiting, when the screen that asked goes away`() =
        runTest(UnconfinedTestDispatcher()) {
            val hold = CompletableDeferred<Unit>()
            client.holdNextWrite = hold
            val gone = launch { repository.createMember("Gale") }
            gone.cancel()
            val again = async { repository.createMember("Gale") }
            assertFalse("it waits for the first create, still out", again.isCompleted)

            hold.complete(Unit)

            assertTrue(again.await() is PkResult.Success)
            assertEquals(listOf("Gale"), client.creates)
        }

    @Test
    fun `a second create for a name still being made waits for the first`() = runTest(UnconfinedTestDispatcher()) {
        val hold = CompletableDeferred<Unit>()
        client.holdNextWrite = hold
        val first = async { repository.createMember("Gale") }
        val second = async { repository.createMember("Gale") }

        hold.complete(Unit)

        assertEquals(first.await(), second.await())
        assertEquals(listOf("Gale"), client.creates)
    }

    @Test
    fun `deleting someone fronting corrects the front, as the same switch without them`() = runTest {
        val m = members()
        val cases = listOf(
            "with others" to listOf(m[0], m[3]),
            "alone, leaving a switch-out" to listOf(m[1]),
        )
        for ((what, fronting) in cases) {
            corrected.clear()
            replaced.clear()
            val front = client.pk.registerSwitch(fronting.map { it.uuid })
            val gone = fronting.first()

            assertEquals(what, Deletion.Done, (repository.deleteMember(gone.uuid) as PkResult.Success).value)

            assertEquals(what, listOf(front), replaced)
            assertEquals(what, listOf(front.copy(members = fronting - gone)), corrected)
        }
    }

    @Test
    fun `deleting someone not fronting tells nobody, but History and the member lists reload`() = runTest {
        val fronting = repository.refreshFronters().let { (it as PkResult.Success).value!!.members.map { m -> m.uuid } }
        val other = members().first { it.uuid !in fronting }
        val counts = repository.switchesChanged.value to repository.membersChanged.value

        repository.deleteMember(other.uuid)

        assertEquals(emptyList<Switch?>(), corrected)
        assertEquals(counts.first + 1 to counts.second + 1, repository.switchesChanged.value to repository.membersChanged.value)
        assertTrue(members().none { it.uuid == other.uuid })
        assertTrue("taken out of past switches", history().none { s -> s.members.any { it.uuid == other.uuid } })
    }

    @Test
    fun `a delete whose answer was lost, retried, still corrects the front from before the first try`() = runTest {
        val m = members()
        val front = client.pk.registerSwitch(listOf(m[0].uuid, m[3].uuid))
        client.loseNextResponse = true
        assertTrue(repository.deleteMember(m[0].uuid) is PkResult.Failure)

        assertEquals(Deletion.Done, (repository.deleteMember(m[0].uuid) as PkResult.Success).value)

        assertEquals(listOf(front), replaced)
        assertEquals(listOf(front.copy(members = listOf(m[3]))), corrected)
    }

    @Test
    fun `a member delete's correction that had to wait isn't sent about a switch made since`() = runTest {
        val m = members()
        client.pk.registerSwitch(listOf(m[0].uuid, m[3].uuid))
        client.failFetchesAfterWrite = 3
        assertTrue(repository.deleteMember(m[0].uuid).isSuccess())
        client.failFetchesAfterWrite = 0

        client.pk.registerSwitch(listOf(m[2].uuid))
        repository.refreshFronters()

        assertEquals(emptyList<Switch?>(), corrected)
    }

    @Test
    fun `a delete answered with a proxy's error, retried, still corrects the front`() = runTest {
        val m = members()
        val front = client.pk.registerSwitch(listOf(m[0].uuid, m[3].uuid))
        client.lostResponse = PluralKitHttpException(502, "Bad Gateway")
        client.loseNextResponse = true
        assertTrue(repository.deleteMember(m[0].uuid) is PkResult.Failure)

        assertEquals(Deletion.Done, (repository.deleteMember(m[0].uuid) as PkResult.Success).value)

        assertEquals(listOf(front.copy(members = listOf(m[3]))), corrected)
    }

    @Test
    fun `a delete PluralKit refuses, or one that couldn't start, counts nothing`() = runTest {
        val counts = Triple(repository.memberEdits.value, repository.membersChanged.value, repository.switchesChanged.value)
        val member = members().first()

        client.refuseNextWrite = PluralKitHttpException(404, "Not Found")
        assertTrue(repository.deleteMember(member.uuid) is PkResult.Failure)
        client.fronterFetchError = IOException("Network unreachable")
        assertTrue(repository.deleteMember(member.uuid) is PkResult.Failure)
        client.fronterFetchError = null

        assertEquals(counts, Triple(repository.memberEdits.value, repository.membersChanged.value, repository.switchesChanged.value))
        assertTrue(members().any { it.uuid == member.uuid })
    }

    @Test
    fun `a member list fetched before a delete settled can't bring the member back`() = runTest(UnconfinedTestDispatcher()) {
        val gone = members().last()
        val hold = CompletableDeferred<Unit>()
        client.holdMemberFetch = hold
        val fetching = async { repository.refreshMembers(force = true) }
        // Deleted elsewhere first, so this delete finds them gone and sends nothing that lands.
        client.pk.deleteMember(gone.uuid)
        repository.deleteMember(gone.uuid)

        hold.complete(Unit)
        fetching.await()

        assertTrue((repository.refreshMembers() as PkResult.Success).value.none { it.uuid == gone.uuid })
    }

    @Test
    fun `a member gone, deleted here or elsewhere, is handed on, and one that couldn't be isn't`() = runTest {
        val (here, elsewhere, kept) = members().takeLast(3)
        client.pk.deleteMember(elsewhere.uuid)

        repository.deleteMember(here.uuid)
        repository.deleteMember(elsewhere.uuid)
        client.refuseNextWrite = PluralKitHttpException(403, "Forbidden")
        repository.deleteMember(kept.uuid)

        assertEquals(listOf(here.uuid, elsewhere.uuid), deleted)
    }

    @Test
    fun `deleting a member already gone says so`() = runTest {
        val gone = members().last()
        client.pk.deleteMember(gone.uuid)

        assertEquals(Deletion.AlreadyGone, (repository.deleteMember(gone.uuid) as PkResult.Success).value)
    }

    @Test
    fun `a member edit is never announced as a new or corrected front`() = runTest {
        val member = members().first()

        repository.updateMember(member.uuid, mapOf(MemberField.Pronouns to "xe/xem"))

        assertEquals(emptyList<Switch?>(), corrected)
        assertEquals(emptyList<Switch>(), registered)
    }

    @Test
    fun `a member edit that fails changes nothing here`() = runTest {
        repository.refreshFronters()
        val before = repository.currentFronters.value

        val result = repository.updateMember("no-such-member", mapOf(MemberField.Name to "X"))

        assertEquals(20002, ((result as PkResult.Failure).error as PluralKitHttpException).code)
        assertEquals(before, repository.currentFronters.value)
    }

    // --- Switches: what changes and who hears about it ---------------------------------------------

    @Test
    fun `fixing the current switch's members corrects the front and tells friends`() = runTest {
        val latest = history().first()
        val newMembers = listOf(members()[4].uuid, members()[5].uuid)

        assertTrue(repository.setSwitchMembers(latest.uuid, newMembers).isSuccess())

        assertEquals(newMembers, repository.currentFronters.value!!.members.map { it.uuid })
        assertEquals(listOf(repository.currentFronters.value), corrected)
        assertEquals(emptyList<Switch>(), registered)
    }

    @Test
    fun `fixing an older switch's members tells nobody`() = runTest {
        val older = history()[1]

        assertTrue(repository.setSwitchMembers(older.uuid, listOf(members()[5].uuid)).isSuccess())

        assertEquals(emptyList<Switch?>(), corrected)
        assertEquals(listOf(members()[5].uuid), history()[1].members.map { it.uuid })
    }

    @Test
    fun `deleting the current switch hands the front back and tells friends`() = runTest {
        val (latest, older) = history()

        assertTrue(repository.deleteSwitch(latest.uuid).isSuccess())

        assertEquals(older, repository.currentFronters.value)
        assertEquals(listOf<Switch?>(older), corrected)
    }

    @Test
    fun `deleting an older switch tells nobody`() = runTest {
        val older = history()[2]

        assertTrue(repository.deleteSwitch(older.uuid).isSuccess())

        assertEquals(emptyList<Switch?>(), corrected)
        assertTrue(history().none { it.uuid == older.uuid })
    }

    @Test
    fun `deleting the last switch tells friends nobody is fronting`() = runTest {
        history().drop(1).forEach { client.pk.deleteSwitch(it.uuid) }

        assertTrue(repository.deleteSwitch(history().single().uuid).isSuccess())

        assertNull(repository.currentFronters.value)
        assertNotNull("loaded, with no switches", repository.loadedFronters.value)
        assertEquals(listOf<Switch?>(null), corrected)
    }

    @Test
    fun `deleting a switch-out hands the front back to the switch before it`() = runTest {
        val before = repository.registerSwitch(listOf(members()[2].uuid))
        val out = client.pk.registerSwitch(emptyList())

        assertTrue(repository.deleteSwitch(out.uuid).isSuccess())

        assertEquals(listOf<Switch?>((before as PkResult.Success).value), corrected)
    }

    @Test
    fun `a delete that can't check the front first deletes nothing`() = runTest {
        val latest = history().first()
        client.fronterFetchFailures = 1

        assertTrue(repository.deleteSwitch(latest.uuid) is PkResult.Failure)

        assertEquals(latest, history().first())
        assertEquals(emptyList<Switch?>(), corrected)
    }

    @Test
    fun `a front changed in Discord isn't taken for a correction`() = runTest {
        // The screen still shows the old latest switch; someone switched elsewhere since.
        val shownLatest = history().first()
        repository.refreshFronters()
        client.pk.registerSwitch(listOf(members()[5].uuid))

        assertTrue(repository.deleteSwitch(shownLatest.uuid).isSuccess())
        assertTrue(repository.setSwitchMembers(history()[1].uuid, listOf(members()[3].uuid)).isSuccess())

        assertEquals(emptyList<Switch?>(), corrected)
        assertEquals(listOf(members()[5].uuid), repository.currentFronters.value!!.members.map { it.uuid })
    }

    @Test
    fun `switch fixes that may have landed are signalled, for screens that list switches`() = runTest {
        val (latest, older) = history()
        val seen = mutableListOf(repository.switchesChanged.value)

        repository.moveSwitch(latest.uuid, older.timestamp.plusSeconds(60))
        seen += repository.switchesChanged.value
        client.loseNextResponse = true
        repository.moveSwitch(latest.uuid, older.timestamp.plusSeconds(120))
        seen += repository.switchesChanged.value
        repository.setSwitchMembers(older.uuid, older.members.map { it.uuid })
        seen += repository.switchesChanged.value
        repository.deleteSwitch(older.uuid)
        seen += repository.switchesChanged.value

        assertEquals("moved, maybe moved, refused, deleted", listOf(0, 1, 2, 2, 3), seen)
    }

    @Test
    fun `moving a switch updates the front's time and tells nobody`() = runTest {
        val (latest, older) = history()
        val to = older.timestamp.plusSeconds(60)

        assertTrue(repository.moveSwitch(latest.uuid, to).isSuccess())

        assertEquals(to, repository.currentFronters.value!!.timestamp)
        assertEquals(emptyList<Switch?>(), corrected)
    }

    @Test
    fun `PluralKit's refusals come back as failures with its code`() = runTest {
        val (latest, older) = history()
        val cases = listOf<Pair<Int, suspend () -> PkResult<*>>>(
            20007 to { repository.moveSwitch("no-such-switch", Instant.now()) },
            40003 to { repository.setSwitchMembers(latest.uuid, listOf(members()[0].uuid, members()[0].uuid)) },
            20002 to { repository.setSwitchMembers(latest.uuid, listOf("no-such-member")) },
        )
        for ((code, call) in cases) {
            val result = call()
            assertEquals(code, ((result as PkResult.Failure).error as PluralKitHttpException).code)
        }
        assertEquals(emptyList<Switch?>(), corrected)
    }

    // --- A response lost after PluralKit applied the write; the user taps Retry -----------------

    @Test
    fun `retrying a lost member edit or members fix succeeds, whatever PluralKit says the second time`() = runTest {
        val members = members()
        val cases = listOf<Pair<String, suspend () -> PkResult<*>>>(
            // The same values again: PluralKit accepts.
            "member edit" to { repository.updateMember(members[1].uuid, mapOf(MemberField.Name to "Bee")) },
            // Already those members: 40004.
            "members fix" to { repository.setSwitchMembers(history()[1].uuid, listOf(members[5].uuid)) },
            // The switch already has that time, so PluralKit says it's taken: 40005.
        )
        for ((what, call) in cases) {
            client.loseNextResponse = true
            assertTrue("$what: first try fails", call() is PkResult.Failure)
        }
        // Each retry repeats exactly what the user asked for.
        assertTrue(repository.updateMember(members[1].uuid, mapOf(MemberField.Name to "Bee")).isSuccess())
        assertTrue(repository.setSwitchMembers(history()[1].uuid, listOf(members[5].uuid)).isSuccess())
        assertEquals("the members fix's retry was refused as already done", listOf<Int?>(40004), client.refusals)
    }

    @Test
    fun `retrying a lost move finds it landed, and doesn't send it again`() = runTest {
        val older = history()[1]
        val to = older.timestamp.minusSeconds(60)
        client.loseNextResponse = true
        assertTrue(repository.moveSwitch(older.uuid, to) is PkResult.Failure)

        assertTrue("the retry", repository.moveSwitch(older.uuid, to).isSuccess())

        assertEquals(to, history()[1].timestamp)
        assertEquals("PluralKit wasn't asked again", emptyList<Int?>(), client.refusals)
    }

    @Test
    fun `a move must stay between the switches either side of it, checked against PluralKit just before`() = runTest {
        val (latest, older, oldest) = history()
        val hour = 3_600L
        val cases = listOf(
            Triple(older, oldest.timestamp.plusSeconds(hour), true),
            Triple(older, latest.timestamp.minusSeconds(60), true),
            Triple(older, oldest.timestamp, false),
            Triple(older, oldest.timestamp.minusSeconds(60), false),
            Triple(older, latest.timestamp, false),
            Triple(older, latest.timestamp.plusSeconds(60), false),
            Triple(latest, Instant.now().minusSeconds(60), true),
            Triple(latest, Instant.now().plusSeconds(hour), false),
        )
        for ((switch, to, allowed) in cases) {
            val before = history()

            val result = repository.moveSwitch(switch.uuid, to)

            if (allowed) {
                assertTrue("$to", result.isSuccess())
                client.pk.moveSwitch(switch.uuid, switch.timestamp)
            } else {
                val refused = (result as PkResult.Failure).error as SwitchTimeOutOfRange
                val index = before.indexOfFirst { it.uuid == switch.uuid }
                assertEquals("$to", before.getOrNull(index + 1)?.timestamp, refused.after)
                assertEquals("$to", before.getOrNull(index - 1)?.timestamp, refused.before.takeIf { index > 0 })
                assertEquals("not sent", before, history())
            }
        }
    }

    @Test
    fun `a move PluralKit refuses as a taken time stays refused`() = runTest {
        val older = history()[1]
        client.refuseNextWrite = PluralKitHttpException(400, "Switch with provided timestamp already exists.", code = 40005)

        val result = repository.moveSwitch(older.uuid, older.timestamp.minusSeconds(60))

        assertEquals(40005, ((result as PkResult.Failure).error as PluralKitHttpException).code)
    }

    @Test
    fun `retrying a lost delete of the current switch succeeds`() = runTest {
        val (latest, older) = history()
        client.loseNextResponse = true
        assertTrue(repository.deleteSwitch(latest.uuid) is PkResult.Failure)

        assertTrue("the retry", repository.deleteSwitch(latest.uuid).isSuccess())

        assertEquals(older, repository.currentFronters.value)
        // The retry found the front already handed back; friends still hear of it.
        assertEquals(listOf<Switch?>(older), corrected)
    }

    @Test
    fun `a move that can't check its neighbors isn't sent`() = runTest {
        val older = history()[1]
        client.recentSwitchesFail = true

        val result = repository.moveSwitch(older.uuid, older.timestamp.minusSeconds(60))

        assertTrue((result as PkResult.Failure).error is IOException)
        assertEquals(older, client.pk.getRecentSwitches(2)[1])
    }

    @Test
    fun `retrying a lost members fix of the current switch still tells friends`() = runTest {
        for (lost in listOf(IOException("Connection reset"), PluralKitHttpException(502, "Bad Gateway"))) {
            val latest = client.pk.registerSwitch(listOf(members()[5].uuid))
            corrected.clear()
            val fix = listOf(members()[4].uuid)
            client.loseNextResponse = true
            client.lostResponse = lost
            assertTrue("$lost", repository.setSwitchMembers(latest.uuid, fix) is PkResult.Failure)

            assertTrue("$lost: the retry", repository.setSwitchMembers(latest.uuid, fix).isSuccess())

            assertEquals("$lost", fix, corrected.single()!!.members.map { it.uuid })
        }
    }

    @Test
    fun `retrying a lost switch succeeds and tells friends once`() = runTest {
        val picked = listOf(members()[4].uuid)
        for (lost in listOf(IOException("Connection reset"), PluralKitHttpException(502, "Bad Gateway"))) {
            client.pk.registerSwitch(listOf(members()[5].uuid))
            registered.clear()
            client.loseNextResponse = true
            client.lostResponse = lost
            assertTrue("$lost", repository.registerSwitch(picked) is PkResult.Failure)
            val landed = history().first()
            assertEquals("$lost", picked, landed.members.map { it.uuid })
            client.refuseNextWrite = PluralKitHttpException(429, "Slow down")
            assertTrue("$lost: told to slow down", repository.registerSwitch(picked) is PkResult.Failure)

            assertTrue("$lost: the retry", repository.registerSwitch(picked).isSuccess())

            assertEquals("$lost", landed, history().first())
            assertEquals("$lost", landed, repository.currentFronters.value)
            assertEquals("$lost", listOf(landed), registered)
        }
    }

    @Test
    fun `a front that isn't this switch's doing is never told to friends as if it were`() = runTest {
        val picked = listOf(members()[4].uuid)
        val refused = PluralKitHttpException(404, "Member not found")
        client.refuseNextWrite = refused
        assertEquals(PkResult.Failure(refused), repository.registerSwitch(picked))
        client.pk.registerSwitch(picked)
        assertTrue("already the front, made elsewhere", repository.registerSwitch(picked) is PkResult.Failure)

        client.pk.registerSwitch(listOf(members()[5].uuid))
        client.loseNextResponse = true
        repository.registerSwitch(picked)
        val since = Switch("since", Instant.now(), listOf(members()[2]))
        client.answerNextFronterFetch = since
        assertTrue("someone else switched right after", repository.registerSwitch(picked) is PkResult.Failure)

        assertEquals(emptyList<Switch>(), registered)
    }

    // --- The fetch after a write ---------------------------------------------------------------

    @Test
    fun `a fetch after a write that fails is tried again`() = runTest {
        val latest = history().first()
        client.fronterFetchFailures = 2

        assertTrue(repository.setSwitchMembers(latest.uuid, listOf(members()[4].uuid)).isSuccess())

        assertEquals(listOf(members()[4].uuid), repository.currentFronters.value!!.members.map { it.uuid })
        assertEquals(1, corrected.size)
    }

    @Test
    fun `a write that worked is a success even if the fetch after it never does`() = runTest {
        val latest = history().first()
        client.fronterFetchFailures = 100
        client.now = { currentTime }

        assertTrue(repository.setSwitchMembers(latest.uuid, listOf(members()[4].uuid)).isSuccess())

        assertEquals("the edit is in PluralKit", listOf(members()[4].uuid), history().first().members.map { it.uuid })
        assertEquals(emptyList<Switch?>(), corrected)
        // Three tries, half a second then a second apart.
        assertEquals(listOf(0L, 500L, 1_500L), client.fetchTimes)
    }

    @Test
    fun `a correction whose fetch failed goes out with the next fetch that works`() = runTest {
        val cases = listOf<Pair<String, suspend () -> PkResult<*>>>(
            "members fix" to { repository.setSwitchMembers(history().first().uuid, listOf(members()[4].uuid)) },
            "delete" to { repository.deleteSwitch(history().first().uuid) },
        )
        for ((what, write) in cases) {
            corrected.clear()
            client.failFetchesAfterWrite = 3
            assertTrue(what, write().isSuccess())
            client.failFetchesAfterWrite = 0
            assertEquals(what, emptyList<Switch?>(), corrected)

            repository.refreshFronters()
            repository.refreshFronters()

            assertEquals(what, listOf(client.pk.getCurrentFronters()), corrected)
        }
    }

    @Test
    fun `each front is told once, however many fixes led to it, and again once friends were told of another`() = runTest {
        repository.refreshFronters()
        val uuid = history().first().uuid
        suspend fun fix(who: Int) = assertTrue(repository.setSwitchMembers(uuid, listOf(members()[who].uuid)).isSuccess())
        client.failFetchesAfterWrite = 3
        fix(4)
        client.failFetchesAfterWrite = 0

        fix(3)
        fix(4)
        fix(3)

        // On the watch, which told friends. This phone hasn't refreshed since.
        val mistake = client.pk.registerSwitch(listOf(members()[0].uuid))
        repository.deleteSwitch(mistake.uuid)

        assertEquals(listOf(3, 4, 3, 3).map { listOf(members()[it].uuid) }, corrected.map { front -> front!!.members.map { it.uuid } })
    }

    @Test
    fun `a delete's correction that had to wait isn't sent about a switch made since`() = runTest {
        client.failFetchesAfterWrite = 3
        assertTrue(repository.deleteSwitch(history().first().uuid).isSuccess())
        client.failFetchesAfterWrite = 0

        // On the watch, in Discord: announced there already.
        client.pk.registerSwitch(listOf(members()[2].uuid))
        repository.refreshFronters()

        assertEquals(emptyList<Switch?>(), corrected)
    }

    @Test
    fun `a correction comes with the front it replaced, so friends needn't hear one they can't tell apart`() = runTest {
        repository.refreshFronters()
        val (latest, _) = history()
        repository.setSwitchMembers(latest.uuid, listOf(members()[4].uuid))
        val fixed = history().first()

        repository.deleteSwitch(fixed.uuid)

        assertEquals(listOf(latest, fixed), replaced)
    }

    @Test
    fun `a members fix back to what this device last saw still tells friends, as another device changed it between`() = runTest {
        repository.refreshFronters()
        val seen = history().first()
        client.pk.setSwitchMembers(seen.uuid, listOf(members()[4].uuid))

        assertTrue(repository.setSwitchMembers(seen.uuid, seen.members.map { it.uuid }).isSuccess())

        assertEquals(listOf(seen.members), corrected.map { it?.members })
    }

    @Test
    fun `the same fix made again tells friends again, when another device undid it between`() = runTest {
        repository.refreshFronters()
        val original = history().first()
        val fix = listOf(members()[4].uuid)
        assertTrue(repository.setSwitchMembers(original.uuid, fix).isSuccess())
        client.pk.setSwitchMembers(original.uuid, original.members.map { it.uuid })
        repository.refreshFronters()

        assertTrue(repository.setSwitchMembers(original.uuid, fix).isSuccess())

        assertEquals(listOf(fix, fix), corrected.map { front -> front!!.members.map { it.uuid } })
    }

    @Test
    fun `a members fix retried after its response was lost still knows the front it replaced`() = runTest {
        repository.refreshFronters()
        val latest = history().first()
        val fix = listOf(members()[4].uuid)
        client.loseNextResponse = true
        repository.setSwitchMembers(latest.uuid, fix)
        repository.refreshFronters()

        assertTrue(repository.setSwitchMembers(latest.uuid, fix).isSuccess())

        assertEquals(listOf(latest), replaced)
    }

    @Test
    fun `the fetch after a write is retried only for failures that might pass`() = runTest {
        val cases = listOf(
            PluralKitHttpException(401, "Unauthorized") to 1,
            PluralKitHttpException(429, "Too Many Requests") to 1,
            PluralKitHttpException(503, "Service Unavailable") to 3,
            IOException("Network unreachable") to 3,
        )
        for ((failure, fetches) in cases) {
            val latest = history().first()
            client.fronterFetchError = failure
            val before = client.fronterFetches

            val other = members().first { m -> latest.members.none { it.uuid == m.uuid } }
            assertTrue(repository.setSwitchMembers(latest.uuid, listOf(other.uuid)).isSuccess())

            assertEquals(failure.toString(), fetches, client.fronterFetches - before)
            client.fronterFetchError = null
        }
    }

    @Test
    fun `a write still lands, and is followed up, when the screen goes away while it's sent`() = runTest {
        val latest = history().first()
        val member = members()[0]
        repository.refreshMembers()
        val cases = listOf<Pair<String, suspend () -> Unit>>(
            "members fix" to { repository.setSwitchMembers(latest.uuid, listOf(members()[4].uuid)) },
            "member edit" to { repository.updateMember(member.uuid, mapOf(MemberField.Name to "Renamed")) },
            "switch" to { repository.registerSwitch(listOf(member.uuid)) },
        )
        for ((what, write) in cases) {
            val hold = CompletableDeferred<Unit>()
            client.holdNextWrite = hold
            val caller = launch { write() }
            runCurrent()

            caller.cancel()
            hold.complete(Unit)
            advanceUntilIdle()
        }

        assertEquals(listOf(members()[4].uuid), corrected.single()!!.members.map { it.uuid })
        assertEquals("Renamed", (repository.refreshMembers() as PkResult.Success).value.first { it.uuid == member.uuid }.name)
        assertEquals("friends are told", listOf(member.uuid), registered.single().members.map { it.uuid })
        assertEquals(registered.single(), repository.currentFronters.value)
    }

    @Test
    fun `the same switch sent again before the first is answered is told once`() = runTest(UnconfinedTestDispatcher()) {
        val who = listOf(members()[4].uuid)
        val hold = CompletableDeferred<Unit>()
        client.holdNextResponse = hold
        val left = launch { repository.registerSwitch(who) }
        left.cancel()
        val again = async { repository.registerSwitch(who) }

        hold.complete(Unit)
        again.await()

        assertEquals(1, registered.size)
    }

    @Test
    fun `closing the repository stops writes still under way, so nothing is announced for them`() = runTest {
        val latest = history().first()
        client.failFetchesAfterWrite = 1
        launch { repository.setSwitchMembers(latest.uuid, listOf(members()[4].uuid)) }
        runCurrent()

        repository.close()
        advanceUntilIdle()
        client.failFetchesAfterWrite = 0
        repository.refreshFronters()

        assertEquals(emptyList<Switch?>(), corrected)
    }

    @Test
    fun `an unchanged member list is refused when it's the first try, and nobody is told`() = runTest {
        val latest = history().first()

        val result = repository.setSwitchMembers(latest.uuid, latest.members.map { it.uuid })

        assertEquals(40004, ((result as PkResult.Failure).error as PluralKitHttpException).code)
        assertEquals(emptyList<Switch?>(), corrected)
    }

    @Test
    fun `a delete says whether it deleted the switch or found it already gone`() = runTest {
        val (latest, older, oldest) = history()
        client.pk.deleteSwitch(oldest.uuid)
        client.loseNextResponse = true
        repository.deleteSwitch(older.uuid)

        assertEquals("deleted elsewhere", Deletion.AlreadyGone, (repository.deleteSwitch(oldest.uuid) as PkResult.Success).value)
        assertEquals("our lost try", Deletion.Done, (repository.deleteSwitch(older.uuid) as PkResult.Success).value)
        assertEquals("a first try", Deletion.Done, (repository.deleteSwitch(latest.uuid) as PkResult.Success).value)
    }

    @Test
    fun `a 404 that isn't PluralKit saying the switch is gone is a failure`() = runTest {
        val latest = history().first()
        client.refuseNextWrite = PluralKitHttpException(404, "Not Found")

        val result = repository.deleteSwitch(latest.uuid)

        assertEquals(404, ((result as PkResult.Failure).error as PluralKitHttpException).statusCode)
        assertEquals(latest, history().first())
    }

    @Test
    fun `a write that worked still corrects the front if the screen goes away while it's fetched`() = runTest {
        val latest = history().first()
        client.fronterFetchFailures = 1
        val write = launch { repository.setSwitchMembers(latest.uuid, listOf(members()[4].uuid)) }
        runCurrent()

        write.cancel()
        advanceUntilIdle()

        assertEquals(listOf(members()[4].uuid), corrected.single()!!.members.map { it.uuid })
    }

    @Test
    fun `a write whose response was lost may have landed, so a fetch from before it is set aside`() =
        runTest(UnconfinedTestDispatcher()) {
            for (lost in listOf(IOException("Connection reset"), PluralKitHttpException(502, "Bad Gateway"))) {
                val latest = client.pk.registerSwitch(listOf(members()[5].uuid))
                val fix = listOf(members()[4].uuid)
                val hold = CompletableDeferred<Unit>()
                client.holdFronterFetch = hold
                launch { repository.refreshFronters() }

                client.loseNextResponse = true
                client.lostResponse = lost
                assertTrue("$lost", repository.setSwitchMembers(latest.uuid, fix) is PkResult.Failure)
                hold.complete(Unit)

                assertEquals("$lost", fix, repository.currentFronters.value!!.members.map { it.uuid })
            }
        }

    @Test
    fun `a switch registered while a fetch was out isn't overwritten by it`() = runTest(UnconfinedTestDispatcher()) {
        val hold = CompletableDeferred<Unit>()
        client.holdFronterFetch = hold
        launch { repository.refreshFronters() }

        val registered = (repository.registerSwitch(listOf(members()[5].uuid)) as PkResult.Success).value
        hold.complete(Unit)

        assertEquals(registered, repository.currentFronters.value)
    }

    @Test
    fun `a write PluralKit refuses for any other reason is a failure, and nothing follows it`() = runTest {
        val latest = history().first()
        val cases = listOf<Pair<String, suspend () -> PkResult<*>>>(
            "member edit" to { repository.updateMember(members()[0].uuid, mapOf(MemberField.Name to "X")) },
            "move" to { repository.moveSwitch(latest.uuid, latest.timestamp.minusSeconds(30)) },
            "members fix" to { repository.setSwitchMembers(latest.uuid, listOf(members()[4].uuid)) },
            "delete" to { repository.deleteSwitch(latest.uuid) },
        )
        for (status in listOf(401, 500)) for ((what, call) in cases) {
            client.refuseNextWrite = PluralKitHttpException(status, "Refused")
            val fetchesBefore = client.fronterFetches

            val result = call()

            assertEquals("$what, $status", status, ((result as PkResult.Failure).error as PluralKitHttpException).statusCode)
            // A delete asks for the front first; nothing fetches after a failed write.
            assertEquals("$what, $status", if (what == "delete") 1 else 0, client.fronterFetches - fetchesBefore)
        }
        assertEquals(latest, history().first())
        assertEquals(emptyList<Switch?>(), corrected)
    }

    @Test
    fun `a fetch that started before a write can't show what the write replaced`() = runTest(UnconfinedTestDispatcher()) {
        val latest = history().first()
        val fix = listOf(members()[4].uuid)
        val hold = CompletableDeferred<Unit>()
        client.holdFronterFetch = hold

        launch { repository.refreshFronters() }
        repository.setSwitchMembers(latest.uuid, fix)
        hold.complete(Unit)

        assertEquals(fix, repository.currentFronters.value!!.members.map { it.uuid })
        assertEquals(fix, repository.loadedFronters.value!!.switch!!.members.map { it.uuid })
    }

    @Test
    fun `a fronters fetch gives up waiting for writes to stop, after three tries`() = runTest {
        var writing = false
        client.duringFronterFetch = {
            // An edit lands during every fetch this test makes (not those the edit itself makes).
            if (!writing) {
                writing = true
                repository.updateMember(members()[0].uuid, mapOf(MemberField.Pronouns to "try ${client.fronterFetches}"))
                writing = false
            }
        }

        val result = repository.refreshFronters()

        assertEquals(client.pk.getCurrentFronters(), (result as PkResult.Success).value)
        assertEquals("three tries, each with an edit and its own fetch", 6, client.fronterFetches)
    }

    @Test
    fun `an older member list fetch can't overwrite a newer one`() = runTest(UnconfinedTestDispatcher()) {
        val member = members().first()
        val hold = CompletableDeferred<Unit>()
        client.holdMemberFetch = hold
        launch { repository.refreshMembers(force = true) }
        // Renamed in Discord, then fetched again while the first fetch is still out.
        client.pk.updateMember(member.uuid, mapOf(MemberField.Name to "Renamed"))
        repository.refreshMembers(force = true)

        hold.complete(Unit)

        val cached = (repository.refreshMembers() as PkResult.Success).value
        assertEquals("Renamed", cached.first { it.uuid == member.uuid }.name)
    }

    @Test
    fun `a front that couldn't be fetched fresh isn't sent as a correction`() = runTest {
        val latest = history().first()
        repository.refreshFronters()
        val fix = listOf(members()[4].uuid)
        // During every fetch after the fix, an unrelated edit is sent and its outcome lost.
        var fixing = true
        client.duringFronterFetch = {
            if (fixing) {
                client.refuseNextWrite = IOException("Connection reset")
                repository.updateMember(members()[1].uuid, mapOf(MemberField.Pronouns to "any"))
            }
        }

        assertTrue(repository.setSwitchMembers(latest.uuid, fix).isSuccess())
        fixing = false
        assertTrue("nothing stale was sent", corrected.all { it!!.members.map { m -> m.uuid } == fix })
        repository.refreshFronters()

        assertEquals(fix, corrected.single()!!.members.map { it.uuid })
    }

    @Test
    fun `a failed front check between a lost delete and its retry doesn't lose that it was the front`() = runTest {
        val (latest, older) = history()
        client.loseNextResponse = true
        assertTrue(repository.deleteSwitch(latest.uuid) is PkResult.Failure)
        client.fronterFetchError = PluralKitHttpException(503, "Service Unavailable")
        assertTrue(repository.deleteSwitch(latest.uuid) is PkResult.Failure)
        client.fronterFetchError = null

        assertTrue("the retry", repository.deleteSwitch(latest.uuid).isSuccess())

        assertEquals(listOf<Switch?>(older), corrected)
    }

    @Test
    fun `forcing a member refresh fetches again`() = runTest {
        val first = (repository.refreshMembers() as PkResult.Success).value

        val forced = (repository.refreshMembers(force = true) as PkResult.Success).value

        assertTrue(first !== forced)
    }

    @Test
    fun `a member list fetched before an edit can't be cached over it`() = runTest(UnconfinedTestDispatcher()) {
        val member = members().first()
        val hold = CompletableDeferred<Unit>()
        client.holdMemberFetch = hold

        launch { repository.refreshMembers(force = true) }
        repository.updateMember(member.uuid, mapOf(MemberField.Name to "Renamed"))
        hold.complete(Unit)

        val cached = (repository.refreshMembers() as PkResult.Success).value
        assertEquals("Renamed", cached.first { it.uuid == member.uuid }.name)
    }
}
