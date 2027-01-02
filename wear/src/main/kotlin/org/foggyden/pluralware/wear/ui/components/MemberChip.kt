package org.foggyden.pluralware.wear.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material.Chip
import androidx.wear.compose.material.ChipDefaults
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.Text
import org.foggyden.pluralware.shared.model.Member
import org.foggyden.pluralware.shared.ui.elapsedSince
import org.foggyden.pluralware.shared.ui.state.FronterStreak
import org.foggyden.pluralware.wear.ui.LocalClock
import org.foggyden.pluralware.wear.ui.theme.indicatorColor

/**
 * Member chip with a coloured identity stripe on the leading edge.
 *
 * Why a stripe and not a full chip background: at typical viewing angles on a
 * watch, glanceability matters more than decoration. The stripe puts identity
 * in your peripheral vision while keeping the label on a neutral surface where
 * it stays readable across all member colours.
 */
@Composable
fun MemberChip(
    member: Member,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    /**
     * 1-based position in the front order. When non-null a numbered badge is
     * shown on the trailing edge — used by the picker so the user can see the
     * order they're setting. Null hides the badge.
     */
    selectionNumber: Int? = null,
) {
    val picked = MaterialTheme.colors.primary
    val row = MaterialTheme.colors.surface
    Chip(
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .then(if (selected) Modifier.border(1.5.dp, picked, MaterialTheme.shapes.large) else Modifier),
        colors = ChipDefaults.chipColors(
            backgroundColor = if (selected) picked.copy(alpha = 0.25f).compositeOver(row) else row,
        ),
        label = {
            MemberLine(member) {
                if (selectionNumber != null) {
                    PositionBadge(number = selectionNumber)
                }
            }
        },
    )
}

/**
 * A member who's fronting, and for how long: ">" when that began before the history we
 * fetched. It looks like a [MemberChip], but there's nothing to tap.
 */
@Composable
fun FronterRow(member: Member, streak: FronterStreak) {
    val elapsed = streak.since.elapsedSince(LocalClock.current.instant())
    val spoken = listOfNotNull(
        member.displayLabel,
        member.pronouns?.takeIf { it.isNotBlank() },
        "fronting for " + (if (streak.truncated) "more than " else "") + elapsed,
    ).joinToString()
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ChipDefaults.Height)
            .clip(MaterialTheme.shapes.large)
            .background(MaterialTheme.colors.surface)
            .padding(ChipDefaults.ContentPadding)
            .semantics(mergeDescendants = true) { contentDescription = spoken },
        contentAlignment = Alignment.CenterStart,
    ) {
        MemberLine(member, (if (streak.truncated) ">" else "") + elapsed)
    }
}

@Composable
private fun MemberLine(member: Member, duration: String? = null, trailing: @Composable () -> Unit = {}) {
    // Cache the parsed/alpha-applied stripe colour per member so
    // scroll-driven recompositions don't re-parse the hex each frame.
    val stripeColor = remember(member.color) { member.indicatorColor() }
    Row(verticalAlignment = Alignment.CenterVertically) {
        ColorStripe(color = stripeColor)
        Spacer(Modifier.width(10.dp))
        Column(member = member, duration = duration, modifier = Modifier.weight(1f))
        trailing()
    }
}

/** Circular 1-based position badge shown on selected picker chips. */
@Composable
private fun PositionBadge(number: Int) {
    Box(
        modifier = Modifier
            .size(20.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colors.primary),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = number.toString(),
            style = MaterialTheme.typography.caption2,
            color = MaterialTheme.colors.onPrimary,
            textAlign = TextAlign.Center,
            maxLines = 1,
        )
    }
}

@Composable
private fun ColorStripe(color: Color) {
    Box(
        modifier = Modifier
            .width(4.dp)
            .height(28.dp)
            .clip(RoundedCornerShape(2.dp))
            .background(color),
    )
}

@Composable
private fun Column(member: Member, duration: String?, modifier: Modifier) {
    val pronouns = member.pronouns?.takeIf { it.isNotBlank() }
    androidx.compose.foundation.layout.Column(modifier = modifier) {
        Text(
            text = member.displayLabel,
            style = MaterialTheme.typography.button,
            color = MaterialTheme.colors.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        // Two texts, so that long pronouns are cut short rather than the duration.
        Row {
            if (pronouns != null) Detail(pronouns, Modifier.weight(1f, fill = false))
            if (duration != null) Detail(if (pronouns != null) " · $duration" else duration)
        }
    }
}

@Composable
private fun Detail(text: String, modifier: Modifier = Modifier) = Text(
    text = text,
    modifier = modifier,
    style = MaterialTheme.typography.caption2,
    color = MaterialTheme.colors.onSurfaceVariant,
    maxLines = 1,
    overflow = TextOverflow.Ellipsis,
)

/** Compact static badge form — used in the recent switches summary, not a button. */
@Composable
fun MemberBadge(member: Member, modifier: Modifier = Modifier) {
    val dotColor = remember(member.color) { member.indicatorColor() }
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(dotColor),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = member.displayLabel,
            style = MaterialTheme.typography.caption1,
            color = MaterialTheme.colors.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
