package org.foggyden.pluralware.shared.notify

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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
}
