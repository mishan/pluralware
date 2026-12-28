package org.foggyden.pluralware.wear.tile

import android.app.Activity
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import androidx.wear.protolayout.DeviceParametersBuilders
import androidx.wear.protolayout.DeviceParametersBuilders.DeviceParameters
import androidx.wear.protolayout.LayoutElementBuilders.Layout
import androidx.wear.protolayout.ResourceBuilders.Resources
import androidx.wear.protolayout.expression.VersionBuilders.VersionInfo
import androidx.wear.tiles.renderer.TileRenderer
import java.util.concurrent.Executor
import org.foggyden.pluralware.shared.fronter.FronterDisplay
import org.robolectric.Shadows.shadowOf

/** The tile as a round watch [dp] across draws it, filling [activity]. */
internal fun tileView(activity: Activity, display: FronterDisplay, dp: Int): View {
    val device = DeviceParameters.Builder()
        .setScreenWidthDp(dp).setScreenHeightDp(dp).setScreenDensity(2f).setFontScale(1f)
        .setScreenShape(DeviceParametersBuilders.SCREEN_SHAPE_ROUND)
        .setDevicePlatform(DeviceParametersBuilders.DEVICE_PLATFORM_WEAR_OS)
        .setRendererSchemaVersion(VersionInfo.Builder().setMajor(1).setMinor(402).build())
        .build()
    val parent = FrameLayout(activity)
    activity.setContentView(parent)
    val inflated = TileRenderer(activity, Executor(Runnable::run)) { }.inflateAsync(
        Layout.fromLayoutElement(fronterTile(activity, display, device)),
        Resources.Builder().setVersion("1").build(),
        parent,
    )
    val deadline = System.currentTimeMillis() + 10_000
    while (!inflated.isDone && System.currentTimeMillis() < deadline) {
        shadowOf(Looper.getMainLooper()).idle()
        Thread.sleep(10)
    }
    check(inflated.isDone) { "the tile wasn't drawn in time" }
    inflated.get()
    val exact = View.MeasureSpec.makeMeasureSpec(dp * 2, View.MeasureSpec.EXACTLY)
    parent.measure(exact, exact)
    parent.layout(0, 0, dp * 2, dp * 2)
    return parent
}
