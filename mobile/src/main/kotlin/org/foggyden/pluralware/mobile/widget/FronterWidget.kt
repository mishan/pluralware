package org.foggyden.pluralware.mobile.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.components.CircleIconButton
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import org.foggyden.pluralware.mobile.MainActivity
import org.foggyden.pluralware.mobile.R
import org.foggyden.pluralware.shared.fronter.FronterDisplay
import org.foggyden.pluralware.shared.fronter.FronterFormatter

/** Who's fronting and since when, with a Switch button from [FronterWidget.WIDE] on. See docs/complication-design.md. */
class FronterWidget : GlanceAppWidget() {
    // Exact, so the fronters fill whatever room the widget is given, in both directions.
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val surfaces = PhoneWidgetSurfaces.get(context)
        provideContent {
            // Within the content, not before it: a slow fetch mustn't outlast the session waiting for it.
            LaunchedEffect(Unit) { surfaces.prepare() }
            // Read from the flow: a widget already showing is recomposed on update, not provided again.
            val display by surfaces.display.collectAsState()
            GlanceTheme {
                display?.let {
                    FronterWidgetContent(it, Clock.systemDefaultZone(), LocalSize.current)
                }
            }
        }
    }

    companion object {
        /**
         * From this width on, the widget has a Switch button: room for the padding,
         * "since 12:59 PM" at the estimated glyph width (14 × 13 sp × 0.6 ≈ 109 dp)
         * and the button's touch target.
         */
        val WIDE = 170.dp
    }
}

class FronterWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget = FronterWidget()

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        // The 30-minute poll: ask PluralKit again rather than redraw what's held.
        PhoneWidgetSurfaces.get(context).poll()
        super.onUpdate(context, appWidgetManager, appWidgetIds)
    }
}

internal val SCREEN = ActionParameters.Key<String>(MainActivity.EXTRA_SCREEN)

/** Brings the app forward, as it was, rather than opening another copy on top. */
internal fun openApp(context: Context): Intent =
    Intent(context, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)

@Composable
internal fun FronterWidgetContent(display: FronterDisplay, clock: Clock, size: DpSize) {
    val context = LocalContext.current
    val wide = size.width >= FronterWidget.WIDE
    // Signed out, the whole widget leads to Home, which offers to connect.
    val switchButton = wide && display != PHONE_WORDING.setup
    val title = display.title.takeIf { it != FronterFormatter.TITLE }
    val since = display.since?.let { since(it, clock) }
    val fontScale = context.resources.configuration.fontScale
    val header = listOfNotNull(
        title?.let { lineHeight(TITLE_SIZE, fontScale) },
        since?.let { lineHeight(SINCE_SIZE, fontScale) },
        BUTTON_CIRCLE.takeIf { switchButton },
    ).maxOrNull()
    val names = fitNames(
        display.names,
        room = WidgetRoom(
            width = size.width - HORIZONTAL_PADDING * 2,
            height = size.height - VERTICAL_PADDING * 2 - (header ?: 0.dp),
            fontScale = fontScale,
        ),
    )
    Box(
        modifier = GlanceModifier
            .fillMaxSize()
            .background(GlanceTheme.colors.widgetBackground)
            .clickable(actionStartActivity(openApp(context)))
            .semantics { contentDescription = display.description },
        contentAlignment = Alignment.TopEnd,
    ) {
        Column(modifier = GlanceModifier.fillMaxSize().padding(horizontal = HORIZONTAL_PADDING, vertical = VERTICAL_PADDING)) {
            if (header != null) {
                Row(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    title?.let {
                        Text(it, style = TextStyle(color = GlanceTheme.colors.primary, fontSize = TITLE_SIZE), maxLines = 1)
                        if (since != null) Spacer(GlanceModifier.width(6.dp))
                    }
                    since?.let {
                        Text(
                            it,
                            style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = SINCE_SIZE),
                            maxLines = 1,
                            modifier = GlanceModifier.defaultWeight(),
                        )
                    }
                    // Keeps the text out from under the button, which sits over this end of the line.
                    if (switchButton) Spacer(GlanceModifier.width(TOUCH_TARGET - HORIZONTAL_PADDING).height(BUTTON_CIRCLE))
                }
            }
            val style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = names.fontSize, fontWeight = FontWeight.Medium)
            if (names.lines.isEmpty()) {
                // Nobody to name: the line says why (signed out, switched out, …).
                Text(display.text, style = style, maxLines = names.rows)
            } else {
                // A line each, so one wider than estimated is cut at its end rather than pushing the rest out.
                names.lines.forEach { Text(it, style = style, maxLines = 1) }
            }
        }
        if (switchButton) {
            // In the corner rather than in the top line, so its 48 dp touch target doesn't make the line
            // that tall: the circle's 8 dp inset lines it up with the line, and the rest of the target
            // reaches into the padding and a little over the first row of names.
            CircleIconButton(
                imageProvider = ImageProvider(R.drawable.widget_switch),
                contentDescription = "Switch fronters",
                onClick = actionStartActivity(openApp(context), actionParametersOf(SCREEN to MainActivity.SCREEN_PICK)),
                modifier = GlanceModifier
                    .size(TOUCH_TARGET)
                    .background(ImageProvider(R.drawable.widget_switch_circle), colorFilter = ColorFilter.tint(GlanceTheme.colors.primary)),
                backgroundColor = null,
                contentColor = GlanceTheme.colors.onPrimary,
            )
        }
    }
}

/** The room the fronters' names have, and the user's font scale. */
internal data class WidgetRoom(val width: Dp, val height: Dp, val fontScale: Float)

/** The names' lines, the size they're drawn at, and how many lines there's room for. */
internal data class FittedNames(val lines: List<String>, val fontSize: TextUnit, val rows: Int)

/**
 * [names] laid out in [room]: at the usual size if every name fits, otherwise
 * at whichever size shows more of them, the usual one on a tie.
 */
internal fun fitNames(names: List<String>, room: WidgetRoom): FittedNames {
    val fits = NAME_SIZES.map { fontSize ->
        val columns = (room.width.value / (fontSize.value * room.fontScale * GLYPH_WIDTH)).toInt()
        val rows = (room.height / lineHeight(fontSize, room.fontScale)).toInt().coerceIn(1, MAX_ROWS)
        Triple(fontSize, rows, NameLayout.fit(names, columns, rows))
    }
    val (fontSize, rows, fit) = fits.first { it.third.shown == fits.maxOf { f -> f.third.shown } }
    return FittedNames(fit.lines, fontSize, rows)
}

private fun lineHeight(fontSize: TextUnit, fontScale: Float): Dp = (fontSize.value * fontScale * LINE_HEIGHT).dp

private val HORIZONTAL_PADDING = 12.dp
private val VERTICAL_PADDING = 8.dp
private val TOUCH_TARGET = 48.dp
/** The Switch button's drawn circle, inset in its touch target by [VERTICAL_PADDING]. */
private val BUTTON_CIRCLE = 32.dp
private val TITLE_SIZE = 12.sp
private val SINCE_SIZE = 13.sp
/** The names' sizes: the usual, then a smaller one if that shows more. */
private val NAME_SIZES = listOf(16.sp, 14.sp)
/** A glyph's width, in ems: a little over Roboto's average, so a line is seldom cut. */
private const val GLYPH_WIDTH = 0.6f
/** A line's height, in ems, with the text's own padding. */
private const val LINE_HEIGHT = 1.35f
/** Glance draws at most 10 children in a column: these and the top line. */
private const val MAX_ROWS = 9

/** A time, not a duration: the widget redraws only when updated, and a duration would go stale. */
internal fun since(at: Instant, clock: Clock): String {
    val local = at.atZone(clock.zone)
    val shown = if (local.toLocalDate() == LocalDate.now(clock)) {
        local.format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT))
    } else {
        local.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))
    }
    return "since $shown"
}
