package org.foggyden.pluralware.wear.tile

import android.content.Context
import androidx.concurrent.futures.SuspendToFutureAdapter
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ColorBuilders.argb
import androidx.wear.protolayout.DeviceParametersBuilders.DeviceParameters
import androidx.wear.protolayout.DimensionBuilders.expand
import androidx.wear.protolayout.LayoutElementBuilders.Box
import androidx.wear.protolayout.LayoutElementBuilders.LayoutElement
import androidx.wear.protolayout.ModifiersBuilders.Clickable
import androidx.wear.protolayout.ModifiersBuilders.Modifiers
import androidx.wear.protolayout.ModifiersBuilders.Semantics
import androidx.wear.protolayout.ResourceBuilders.Resources
import androidx.wear.protolayout.TimelineBuilders.Timeline
import androidx.wear.protolayout.material.ChipColors
import androidx.wear.protolayout.material.CompactChip
import androidx.wear.protolayout.material.Text
import androidx.wear.protolayout.material.Typography
import androidx.wear.protolayout.material.layouts.PrimaryLayout
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders.Tile
import androidx.wear.tiles.TileService
import com.google.common.util.concurrent.ListenableFuture
import org.foggyden.pluralware.shared.fronter.FronterSource
import org.foggyden.pluralware.wear.MainActivity
import org.foggyden.pluralware.shared.fronter.FronterDisplay
import org.foggyden.pluralware.wear.complication.FronterSurfaces
import org.foggyden.pluralware.wear.complication.WATCH_WORDING

/**
 * A tile showing the current fronter(s) with a "Switch" chip that opens the picker.
 *
 * What it shows is decided by the same [org.foggyden.pluralware.shared.fronter.FronterSource]
 * as the complication, so the two never disagree.
 *
 * Freshness is twofold: a coarse [FRESHNESS_INTERVAL_MS] catches switches made
 * off the watch, and [FronterSurfaces.publish] refreshes it the moment the app
 * sees the fronter change.
 */
class FronterTileService : TileService() {

    override fun onTileRequest(
        requestParams: RequestBuilders.TileRequest,
    ): ListenableFuture<Tile> = SuspendToFutureAdapter.launchFuture {
        val display = FronterSurfaces.source(this@FronterTileService).current()
        Tile.Builder()
            .setResourcesVersion(RESOURCES_VERSION)
            .setFreshnessIntervalMillis(FRESHNESS_INTERVAL_MS)
            .setTileTimeline(
                Timeline.fromLayoutElement(fronterTile(this@FronterTileService, display, requestParams.deviceConfiguration)),
            )
            .build()
    }

    override fun onTileResourcesRequest(
        requestParams: RequestBuilders.ResourcesRequest,
    ): ListenableFuture<Resources> = SuspendToFutureAdapter.launchFuture {
        // No bundled images; just version the (empty) resource set.
        Resources.Builder().setVersion(RESOURCES_VERSION).build()
    }

    private companion object {
        const val RESOURCES_VERSION = "1"
        // Coarse: switches are infrequent and pushes cover the urgent case.
        const val FRESHNESS_INTERVAL_MS = 10L * 60L * 1000L
    }
}

// PluralWare palette as ARGB ints — ProtoLayout uses int colors, not Compose Color.
private const val COLOR_AMBER = 0xFFE6A12B.toInt()
private const val COLOR_TEXT = 0xFFC9CBD3.toInt()
private const val COLOR_BLACK = 0xFF000000.toInt()

/** [display], with the button that fits it. Anywhere else on the tile opens the app. */
internal fun fronterTile(context: Context, display: FronterDisplay, device: DeviceParameters): LayoutElement {
    val (text, button, action) = when (display) {
        WATCH_WORDING.setup -> Triple("Not set up yet", "Set up", context.open("set_up"))
        WATCH_WORDING.signInAgain -> Triple(display.text, "Reconnect", context.open("reconnect"))
        else -> Triple(display.text, "Switch", context.open("switch", picker = true))
    }
    val content = PrimaryLayout.Builder(device)
        .setResponsiveContentInsetEnabled(true)
        .setPrimaryLabelTextContent(
            Text.Builder(context, display.title)
                .setTypography(Typography.TYPOGRAPHY_CAPTION1)
                .setColor(argb(COLOR_AMBER))
                .build(),
        )
        .setContent(
            Text.Builder(context, text)
                // Read out every fronter, not the "+N" the line collapses to.
                .setModifiers(
                    Modifiers.Builder()
                        .setSemantics(
                            Semantics.Builder().setContentDescription(display.description).build(),
                        )
                        .build(),
                )
                .setTypography(Typography.TYPOGRAPHY_TITLE3)
                .setColor(argb(COLOR_TEXT))
                .setMaxLines(3)
                .build(),
        )
        .setPrimaryChipContent(
            CompactChip.Builder(context, button, action, device)
                .setChipColors(ChipColors(COLOR_AMBER, COLOR_BLACK))
                .build(),
        )
        .build()
    return Box.Builder()
        .setWidth(expand())
        .setHeight(expand())
        .setModifiers(Modifiers.Builder().setClickable(context.open("open_app")).build())
        .addContent(content)
        .build()
}

private fun Context.open(id: String, picker: Boolean = false): Clickable = Clickable.Builder()
    .setId(id)
    .setOnClick(
        ActionBuilders.LaunchAction.Builder()
            .setAndroidActivity(
                ActionBuilders.AndroidActivity.Builder()
                    .setPackageName(packageName)
                    .setClassName(MainActivity::class.java.name)
                    .addKeyToExtraMapping(MainActivity.EXTRA_PICKER, ActionBuilders.booleanExtra(picker))
                    .build(),
            )
            .build(),
    )
    .build()
