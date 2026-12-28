package hyunh.artemis.sdk.internal.layout

import android.annotation.TargetApi
import android.content.res.Resources
import android.os.Build
import android.util.DisplayMetrics
import android.view.View
import android.view.WindowInsets
import hyunh.artemis.core.DeviceSettings
import hyunh.artemis.core.Insets

/**
 * The device settings [root]'s window is drawn with. [resources] are the window's activity's, so per-app settings such as
 * the app's own locale are the ones the app sees. Called on the main thread.
 */
internal fun readDeviceSettings(root: View, resources: Resources): DeviceSettings {
    val config = resources.configuration
    val insets = root.rootWindowInsets
    return DeviceSettings(
        fontScale = config.fontScale,
        boldText = if (Build.VERSION.SDK_INT >= 31) boldTextOf(config.fontWeightAdjustment) else null,
        widthPx = root.width,
        heightPx = root.height,
        widthDp = config.screenWidthDp,
        heightDp = config.screenHeightDp,
        smallestWidthDp = config.smallestScreenWidthDp,
        densityDpi = config.densityDpi,
        defaultDensityDpi = DisplayMetrics.DENSITY_DEVICE_STABLE.takeIf { it > 0 },
        darkMode = isNightMode(config.uiMode),
        locale = config.locales.takeIf { !it.isEmpty }?.get(0)?.toLanguageTag().orEmpty(),
        rtl = config.layoutDirection == View.LAYOUT_DIRECTION_RTL,
        statusBar = insets?.let { if (Build.VERSION.SDK_INT >= 30) it.insetsOf(WindowInsets.Type.statusBars()) else null },
        navigationBar = insets?.let { if (Build.VERSION.SDK_INT >= 30) it.insetsOf(WindowInsets.Type.navigationBars()) else null },
        cutout = insets?.let(::cutoutOf),
    )
}

/**
 * Below API 30 the status and navigation bars come as one sum, so they are left unknown. The cutout has its own value
 * from API 28.
 */
private fun cutoutOf(insets: WindowInsets): Insets? = when {
    Build.VERSION.SDK_INT >= 30 -> insets.insetsOf(WindowInsets.Type.displayCutout())
    Build.VERSION.SDK_INT >= 28 -> insets.displayCutout.let { cutout ->
        if (cutout == null) Insets.ZERO else Insets(cutout.safeInsetLeft, cutout.safeInsetTop, cutout.safeInsetRight, cutout.safeInsetBottom)
    }
    else -> null
}

@TargetApi(30)
private fun WindowInsets.insetsOf(types: Int): Insets = getInsets(types).let { Insets(it.left, it.top, it.right, it.bottom) }
