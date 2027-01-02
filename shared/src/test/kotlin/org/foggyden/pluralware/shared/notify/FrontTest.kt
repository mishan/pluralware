package org.foggyden.pluralware.shared.notify

import io.mockk.coEvery
import io.mockk.mockk
import java.io.File
import java.time.Instant
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.foggyden.pluralware.shared.model.Member
import org.foggyden.pluralware.shared.model.MemberPrivacy
import org.foggyden.pluralware.shared.model.Switch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** From the fixtures web-receiver/test/follows.test.mjs reads too. */
class FrontTest {
    @Test
    fun `only what a payload should hold of a front is shown`() {
        val cases = Json.parseToJsonElement(File(System.getProperty("pluralware.frontFixtures")).readText()).jsonArray
        assertTrue(cases.isNotEmpty())
        val words = mapOf("system" to "Sample", "text" to "Words", "switchedAt" to "2026-01-15T12:00:00Z")
        for (case in cases.map { it.jsonObject }) {
            val sent = JsonObject(words.mapValues { JsonPrimitive(it.value) } + case.getValue("payload").jsonObject)
            val shown = SwitchPayload.fromBytes(sent.toString().toByteArray())!!.shownFront()
            val expected = case.getValue("shown").takeIf { it != JsonNull }?.let { Json.decodeFromJsonElement(Front.serializer(), it) }
            assertEquals(case.getValue("case").jsonPrimitive.content, expected, shown)
        }
    }

    private val friend = Friend.Private("p1", "Sam", FollowCode("Sam", "https://push.example/sam", "PUB", "AUTH"), details = true)
    private val words = SwitchPayload("Sample", "Words", "2026-01-15T12:00:00Z")

    /** Every part says whose and what it is, so one that leaks can be named. */
    private fun member(id: String, known: Boolean, private: Set<MemberPrivacy>, host: String = "https://cdn.pluralkit.me/") = Member(
        "pk$id", "uuid-$id", "name-$id", displayName = "label-$id", pronouns = "pronouns-$id", color = "d9962b",
        avatarUrl = "${host}avatar-$id", description = "description-$id", privateParts = private,
        publicParts = if (known) MemberPrivacy.entries.toSet() - private else emptySet(),
    )

    @Test
    fun `a friend is sent only public details, of members named to them, and only if they may see them`() {
        val parts = listOf(MemberPrivacy.Avatar, MemberPrivacy.Pronouns, MemberPrivacy.Visibility)
        val privates = (0 until 8).map { bits -> parts.filterIndexed { i, _ -> bits shr i and 1 == 1 }.toSet() }
        val hosts = listOf("https://cdn.pluralkit.me/", "https://cdn.discordapp.com/avatars/1/")
        val nameds = listOf(setOf("uuid-a"), setOf("uuid-a", "uuid-b"), emptySet())
        for (known in YES_NO) for (private in privates) for (host in hosts) for (details in YES_NO) for (links in YES_NO) for (named in nameds) {
            val fronters = listOf("a", "b").map { member(it, known, private, host) }
            val config = SharingConfig(sharedMemberUuids = named, systemId = "the-system")
            val sent = String(words.detailed(friend.copy(details = details, links = links), fronters, config).toBytes())
            val case = "known=$known private=$private host=$host details=$details links=$links named=$named: $sent"
            fun public(part: MemberPrivacy) = known && part !in private
            for (id in listOf("a", "b")) {
                val isNamed = "uuid-$id" in named
                assertEquals(case, isNamed && (details || links), "label-$id" in sent)
                assertEquals(case, isNamed && details, "\"label-$id\"" in sent && "color" in sent)
                assertEquals(case, isNamed && details && public(MemberPrivacy.Pronouns), "pronouns-$id" in sent)
                assertEquals(case, isNamed && details && public(MemberPrivacy.Avatar) && "pluralkit" in host, "avatar-$id" in sent)
                assertEquals(case, isNamed && links && public(MemberPrivacy.Visibility), "pk$id" in sent)
                for (never in listOf("uuid-$id", "name-$id", "description-$id")) assertTrue("$never in $case", never !in sent)
            }
            assertEquals(case, links, "the-system" in sent)
            assertEquals(case, (details || links) && named.size == 1, "\"more\":true" in sent)
            if (!details && !links) assertEquals(case, String(words.toBytes()), sent)
        }
    }

    @Test
    fun `a front too long for a push of the usual size loses its avatars, then all but the words`() {
        fun sent(count: Int): SwitchPayload {
            val fronters = List(count) { member("$it", true, emptySet(), "https://cdn.pluralkit.me/" + "x".repeat(200)) }
            return words.detailed(friend, fronters, SharingConfig(sharedMemberUuids = fronters.map { it.uuid }.toSet())).also {
                assertTrue("$count", it.toBytes().size <= WebPushCrypto.USUAL_ROOM)
            }
        }
        assertEquals(listOf(3, 3), sent(3).front.let { listOf(it.size, it.count { f -> f.avatar != null }) })
        assertEquals(listOf(15, 0), sent(15).front.let { listOf(it.size, it.count { f -> f.avatar != null }) })
        assertEquals(words, sent(100))
    }

    @Test
    fun `each friend is sent what they may see, of a switch and of its correction`() = runTest {
        val sent = mutableListOf<Pair<String, List<String>>>()
        val webPush = mockk<WebPushSender>()
        coEvery { webPush.send(any(), any(), any()) } answers {
            sent += firstArg<Friend.Private>().id to thirdArg<SwitchPayload>().let { p -> p.front.map { it.name } + listOfNotNull(p.pk) }
            SendOutcome.Delivered
        }
        val config = SharingConfig(
            friends = listOf(friend, friend.copy(id = "words", details = false), friend.copy(id = "links", details = false, links = true)),
            vapid = Vapid.generate(), sharedMemberUuids = setOf("uuid-a"), systemId = "the-system",
        )
        val switch = Switch("s", Instant.EPOCH, listOf("a", "b").map { member(it, true, emptySet()) })
        val sharer = SwitchSharer(webPush, mockk(), mockk())

        sharer.announce(config, switch)
        sharer.announceCorrection(config, switch)
        sharer.announceCorrection(config, null)
        for (each in config.friends) sharer.test(config, each, Instant.EPOCH)

        val named = setOf("p1" to listOf("label-a"), "words" to emptyList(), "links" to listOf("label-a", "the-system"))
        val switchedOut = setOf("p1" to emptyList<String>(), "words" to emptyList(), "links" to listOf("the-system"))
        val tests = setOf("p1" to emptyList<String>(), "words" to emptyList(), "links" to emptyList())
        assertEquals(listOf(named, named, switchedOut, tests), sent.chunked(3).map { it.toSet() })
    }

    private companion object {
        val YES_NO = listOf(true, false)
    }
}
