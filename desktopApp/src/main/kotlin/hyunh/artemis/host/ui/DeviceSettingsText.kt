package hyunh.artemis.host.ui

import hyunh.artemis.core.DeviceSettings
import hyunh.artemis.core.Insets

/** The groups of device settings, each under a heading of its own. */
enum class SettingGroup { Text, Screen, Display, Appearance, SystemBars }

/**
 * One device setting. Its [name] is the same in every language.
 *
 * @property default the value the device ships with, set only when the user changed it from that
 */
data class Setting(val name: String, val value: String, val type: ValueType, val default: String? = null)

/** Every device setting, by group. */
fun settings(of: DeviceSettings): Map<SettingGroup, List<Setting>> = with(of) {
    mapOf(
        SettingGroup.Text to listOf(
            Setting("fontScale", factor(fontScale), ValueType.Number, if (fontScaled) "1" else null),
            literal("boldText", boldText),
        ),
        SettingGroup.Screen to listOf(
            Setting("size (dp)", "$widthDp × $heightDp", ValueType.Number),
            Setting("size (px)", "$widthPx × $heightPx", ValueType.Number),
            Setting("smallestWidth (dp)", "$smallestWidthDp", ValueType.Number),
            Setting("orientation", if (landscape) "landscape" else "portrait", ValueType.Literal),
        ),
        SettingGroup.Display to listOf(
            Setting("densityDpi", "$densityDpi", ValueType.Number, if (displayScaled) "$defaultDensityDpi" else null),
            Setting("density", factor(density), ValueType.Number),
        ),
        SettingGroup.Appearance to listOf(
            literal("darkMode", darkMode),
            Setting("locale", locale, ValueType.Text),
            literal("rtl", rtl),
        ),
        SettingGroup.SystemBars to listOf(
            bar("statusBar (dp)", statusBar, density),
            bar("navigationBar (dp)", navigationBar, density),
            bar("cutout (dp)", cutout, density),
        ),
    )
}

private fun literal(name: String, value: Boolean?) =
    if (value == null) Setting(name, ABSENT, ValueType.Absent) else Setting(name, "$value", ValueType.Literal)

/**
 * The sides a system bar or cutout takes up, like "top 48". It moves to another side when the device is turned. Absent
 * when the Android version does not tell.
 */
private fun bar(name: String, insets: Insets?, density: Float): Setting {
    if (insets == null) return Setting(name, ABSENT, ValueType.Absent)
    val sides = listOf("left" to insets.left, "top" to insets.top, "right" to insets.right, "bottom" to insets.bottom)
        .filter { (_, px) -> px != 0 }
        .joinToString(", ") { (side, px) -> "$side ${dpText(px / density)}" }
    return Setting(name, sides.ifEmpty { "0" }, ValueType.Number)
}

/**
 * A setting worth seeing at a glance.
 *
 * @property changed whether the user changed it from what the device ships with, which often explains a broken layout
 */
data class SettingHighlight(val text: String, val changed: Boolean = false)

/** The settings to show without expanding the rest. Those that are off, such as bold text, are left out. */
fun Strings.highlights(of: DeviceSettings): List<SettingHighlight> = buildList {
    add(SettingHighlight(fontScale(factor(of.fontScale)), of.fontScaled))
    if (of.boldText == true) add(SettingHighlight(boldText, changed = true))
    add(SettingHighlight("${of.widthDp} × ${of.heightDp} dp"))
    add(SettingHighlight("${of.densityDpi} dpi", of.displayScaled))
    add(SettingHighlight(darkMode(of.darkMode)))
    add(SettingHighlight(of.locale))
    if (of.rtl) add(SettingHighlight("RTL"))
}

/** A scale to two decimal places without trailing zeros, like "1.3" or "2.63". */
internal fun factor(value: Float): String =
    java.math.BigDecimal(value.toDouble()).setScale(2, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
