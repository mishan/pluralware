package org.foggyden.pluralware.mobile.widget

import org.junit.Assert.assertEquals
import org.junit.Test

class NameLayoutTest {

    private val crew = listOf("Alex", "Bea", "Cam", "Dani", "Eli", "Fen")

    @Test
    fun `names that fit share a line, with no label before them`() {
        assertEquals(listOf("Alex, Bea, Cam"), NameLayout.lines(crew.take(3), columns = 20, rows = 1))
    }

    @Test
    fun `names wrap onto every line there's room for`() {
        assertEquals(
            listOf("Alex, Bea, Cam,", "Dani, Eli, Fen"),
            NameLayout.lines(crew, columns = 16, rows = 2),
        )
    }

    @Test
    fun `whoever doesn't fit is counted at the end`() {
        assertEquals(listOf("Alex, Bea +4"), NameLayout.lines(crew, columns = 12, rows = 1))
    }

    @Test
    fun `long names are shortened when that shows everyone`() {
        val names = listOf("Alexandria", "Bartholomew")
        assertEquals(listOf("Alexandr…, Bartholo…"), NameLayout.lines(names, columns = 20, rows = 1))
    }

    @Test
    fun `names are kept whole when shortening shows nobody more`() {
        val names = listOf("Alexandria", "Bartholomew", "Constantine")
        assertEquals(listOf("Alexandria +2"), NameLayout.lines(names, columns = 14, rows = 1))
    }

    @Test
    fun `a name wider than the line is cut to it`() {
        assertEquals(listOf("Bartho…"), NameLayout.lines(listOf("Bartholomew"), columns = 7, rows = 1))
    }

    @Test
    fun `a name cut to fit leaves room for its comma`() {
        assertEquals(
            listOf("Alex…,", "Robe…,", "Morgan"),
            NameLayout.lines(listOf("Alexis", "Robert", "Morgan"), columns = 6, rows = 4),
        )
    }

    @Test
    fun `with room for only one name, it's cut to leave room for the count`() {
        val names = listOf("Alexandria", "Bartholomew", "Constantine")
        assertEquals(listOf("Ale… +2"), NameLayout.lines(names, columns = 7, rows = 1))
    }

    @Test
    fun `with no room for a name beside the count, the count is shown`() {
        val names = List(120) { "Name$it" }
        assertEquals(listOf("+120"), NameLayout.lines(names, columns = 4, rows = 1))
    }

    @Test
    fun `nobody to name takes no lines`() {
        assertEquals(emptyList<String>(), NameLayout.lines(emptyList(), columns = 20, rows = 3))
    }

    @Test
    fun `wide characters count double and are never split`() {
        assertEquals(4, NameLayout.width("ゆき"))
        assertEquals(2, NameLayout.width("🏳️‍🌈"))
        assertEquals("ゆ…", NameLayout.shorten("ゆきこ", 4))
        assertEquals("Sky…", NameLayout.shorten("Sky 🏳️‍🌈 star", 5))
    }
}
