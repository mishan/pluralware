package org.foggyden.pluralware.shared.fronter

import org.foggyden.pluralware.shared.model.Member
import org.foggyden.pluralware.shared.model.Switch

/**
 * Pure mapping from a [Switch] (or its absence) to the strings a LONG_TEXT
 * complication renders. Kept free of Android types so it's unit-testable on the
 * JVM; the service ([FronterComplicationService]) wraps these into
 * `ComplicationData`.
 *
 * Three switch states:
 *  - `null`     → the system has no registered switches (PluralKit 204).
 *  - switch-out → a [Switch] with no members.
 *  - fronting   → one or more members; order is meaningful (index 0 is
 *                 PluralKit's proxy fronter), so we never sort.
 */
object FronterFormatter {

    /** Static title shown alongside the body on faces that render long-text titles. */
    const val TITLE = "Fronter"

    /** What starts a [body] that names anyone. */
    const val FRONTING = "Fronting: "

    /** How many names to spell out before collapsing the rest into "+N". */
    private const val MAX_NAMES = 2

    /** Body line for the complication. */
    fun body(switch: Switch?): String = when {
        switch == null -> "No switches yet"
        switch.isSwitchOut -> "Switched out"
        else -> FRONTING + joinNames(switch.members, capped = true)
    }

    /** Screen-reader description; never truncated so every fronter is read out. */
    fun contentDescription(switch: Switch?): String = when {
        switch == null -> "No registered switches"
        switch.isSwitchOut -> "Switched out — nobody fronting"
        else -> "Current fronter: " + joinNames(switch.members, capped = false)
    }

    /** Every fronter's name, in order; none for no switches or a switch-out. */
    fun names(switch: Switch?): List<String> = switch?.members.orEmpty().map { it.displayLabel }

    /**
     * [body], or its screen-reader text, when it mustn't say who. None are known for a line
     * cached before names were kept with it.
     */
    fun count(names: List<String>): String = if (names.isEmpty()) "Fronting" else "${names.size} fronting"

    private fun joinNames(members: List<Member>, capped: Boolean): String {
        val labels = members.map { it.displayLabel }
        if (!capped || labels.size <= MAX_NAMES) return labels.joinToString(", ")
        val shown = labels.take(MAX_NAMES).joinToString(", ")
        return "$shown +${labels.size - MAX_NAMES}"
    }
}
