package org.foggyden.pluralware.mobile.widget

import java.text.BreakIterator

/**
 * Lays fronters' names out in the room a widget has, as many as fit.
 *
 * A widget can't measure text, so room is counted in columns of an average
 * glyph, with CJK and emoji counted as two. Names are packed into lines,
 * shortened (with "…") if that shows more of them, and whoever doesn't fit
 * is counted in a closing "+N". Each line is drawn as its own one-line text,
 * so a line that's wider than estimated is cut at its end, not lost.
 */
internal object NameLayout {

    /** Longest a name is kept when shortening shows more names; tried in this order. */
    private val CAPS = listOf(Int.MAX_VALUE, 16, 12, 9, 6)

    /** Lines [names] take in [rows] lines of [columns]: every name if it can be, otherwise the most. */
    fun lines(names: List<String>, columns: Int, rows: Int): List<String> = fit(names, columns, rows).lines

    /** How many of [names] [lines] shows, its cap, and its lines. */
    data class Fit(val shown: Int, val cap: Int, val lines: List<String>)

    fun fit(names: List<String>, columns: Int, rows: Int): Fit {
        if (names.isEmpty()) return Fit(0, Int.MAX_VALUE, emptyList())
        val width = columns.coerceAtLeast(MIN_COLUMNS)
        val height = rows.coerceAtLeast(1)
        val fits = CAPS.map { cap ->
            val short = names.map { shorten(it, minOf(cap, width)) }
            // The most names that fit, the rest counted in "+N".
            (names.size downTo 0).firstNotNullOf { shown -> pack(short, shown, width, height)?.let { Fit(shown, cap, it) } }
        }
        // All of them in full if possible; else as many as can be shown, at the longest cap that shows them.
        val best = fits.first { it.shown == fits.maxOf(Fit::shown) }
        return if (best.shown == 0) firstBesideCount(names, width) ?: best else best
    }

    /**
     * Not even the shortest cap fits a name beside its "+N": the first name cut to
     * what's left of the line, then the count; null if there's no room for both.
     */
    private fun firstBesideCount(names: List<String>, columns: Int): Fit? {
        val rest = "+${names.size - 1}"
        val room = columns - width(rest) - 1
        if (room < MIN_NAME) return null
        return Fit(1, room, listOf("${shorten(names[0], room)} $rest"))
    }

    /** [names]' first [shown] in lines no wider than [columns], then "+N" for the rest; null if that takes more than [rows]. */
    private fun pack(names: List<String>, shown: Int, columns: Int, rows: Int): List<String>? {
        val lines = mutableListOf<String>()
        var line = ""
        for (i in 0 until shown) {
            // Commas between names, each leaving a column for its own; none before "+N".
            val piece = if (i < shown - 1) shorten(names[i], columns - 1) + "," else names[i]
            line = when {
                line.isEmpty() -> piece
                width("$line $piece") <= columns -> "$line $piece"
                // A row once started is never taken back: past the last one, this can't fit.
                lines.size + 1 >= rows -> return null
                else -> {
                    lines += line
                    piece
                }
            }
            if (width(line) > columns) return null
        }
        if (shown < names.size) {
            val rest = "+${names.size - shown}"
            line = when {
                line.isEmpty() -> rest
                width("$line $rest") <= columns -> "$line $rest"
                lines.size + 1 >= rows -> return null
                else -> {
                    lines += line
                    rest
                }
            }
        }
        if (line.isNotEmpty()) lines += line
        return lines.takeIf { it.size <= rows }
    }

    /** [name], cut to [columns] with "…" if it's wider. */
    fun shorten(name: String, columns: Int): String {
        if (width(name) <= columns) return name
        val kept = StringBuilder()
        var used = 0
        forEachCharacter(name) { character ->
            val w = width(character)
            // Room for the "…" after it.
            if (used + w > columns - 1) return@forEachCharacter false
            kept.append(character)
            used += w
            true
        }
        return kept.toString().trimEnd() + "…"
    }

    /** Columns [text] takes: one a character, two for wide ones. */
    fun width(text: String): Int {
        var total = 0
        forEachCharacter(text) { total += characterWidth(it); true }
        return total
    }

    private fun characterWidth(character: String): Int {
        val first = character.codePointAt(0)
        val wide = first >= 0x1F000 ||
            Character.UnicodeScript.of(first) in WIDE_SCRIPTS ||
            Character.UnicodeBlock.of(first) in WIDE_BLOCKS
        return if (wide) 2 else 1
    }

    /** Calls [each] with each user-perceived character of [text] until it returns false. */
    private inline fun forEachCharacter(text: String, each: (String) -> Boolean) {
        val breaks = BreakIterator.getCharacterInstance()
        breaks.setText(text)
        var start = breaks.first()
        var end = breaks.next()
        while (end != BreakIterator.DONE) {
            if (!each(text.substring(start, end))) return
            start = end
            end = breaks.next()
        }
    }

    private const val MIN_COLUMNS = 4

    /** The fewest columns a name is cut to beside its "+N": a letter and "…". */
    private const val MIN_NAME = 2

    private val WIDE_SCRIPTS = setOf(
        Character.UnicodeScript.HAN,
        Character.UnicodeScript.HIRAGANA,
        Character.UnicodeScript.KATAKANA,
        Character.UnicodeScript.HANGUL,
    )

    private val WIDE_BLOCKS = setOf(
        Character.UnicodeBlock.MISCELLANEOUS_SYMBOLS,
        Character.UnicodeBlock.DINGBATS,
        Character.UnicodeBlock.HALFWIDTH_AND_FULLWIDTH_FORMS,
    )
}
