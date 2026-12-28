package hyunh.artemis.host.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import hyunh.artemis.host.layout.DeviceSettings
import hyunh.artemis.host.layout.SettingsReport

/** The least width of a column of settings. */
private val SETTING_COLUMN_WIDTH = 232.dp

private val SETTING_NAME_WIDTH = 128.dp

/** The most room the expanded settings take from the tree and screenshot below. They scroll beyond it. */
private val SETTINGS_MAX_HEIGHT = 264.dp

/**
 * The device settings a capture was taken with, between the capture bar and the tree and screenshot: the ones that matter
 * most in one line, and all of them below it while [expanded]. They belong to the whole capture, so they stay out of the
 * property panel, which is about one node.
 */
@Composable
fun DeviceSettingsBar(report: SettingsReport, expanded: Boolean, onExpandedChange: (Boolean) -> Unit) {
    val strings = LocalStrings.current
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow)) {
        when (report) {
            is SettingsReport.Captured -> {
                BarRow(Modifier.clickable(role = Role.Button) { onExpandedChange(!expanded) }, { FoldArrow(expanded) }) {
                    strings.highlights(report.settings).forEach { HighlightTag(it) }
                }
                if (expanded) AllSettings(report.settings)
            }
            is SettingsReport.NeedsNewerSdk -> BarRow(
                icon = { Icon(HostIcons.Info, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant) },
            ) {
                Text(
                    strings.deviceSettingsNeedSdk(report.since, report.sdkVersion),
                    Modifier.padding(top = 3.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
    HorizontalDivider()
}

@Composable
private fun BarRow(modifier: Modifier = Modifier, icon: @Composable () -> Unit, content: @Composable () -> Unit) {
    Row(modifier.fillMaxWidth().heightIn(min = 36.dp).padding(start = 12.dp, end = 16.dp, top = 6.dp, bottom = 6.dp)) {
        Row(Modifier.height(22.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(20.dp), contentAlignment = Alignment.CenterStart) { icon() }
            Text(LocalStrings.current.deviceSettings, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
        }
        FlowRow(
            Modifier.weight(1f).padding(start = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) { content() }
    }
}

@Composable
private fun HighlightTag(highlight: SettingHighlight) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(5.dp)
    Box(
        Modifier
            .height(22.dp)
            .background(if (highlight.changed) colors.tertiaryContainer else colors.surface, shape)
            .border(1.dp, if (highlight.changed) hostColors.warning.copy(alpha = 0.35f) else colors.outlineVariant, shape)
            .padding(horizontal = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            highlight.text,
            style = MaterialTheme.typography.labelMedium,
            color = if (highlight.changed) colors.onTertiaryContainer else colors.onSurface,
            maxLines = 1,
        )
    }
}

@Composable
private fun AllSettings(settings: DeviceSettings) {
    val groups = remember(settings) { settings(settings) }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val count = ((maxWidth - 32.dp) / SETTING_COLUMN_WIDTH).toInt().coerceIn(1, groups.size)
        val columns = remember(groups, count) { columns(groups, count) }
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(max = SETTINGS_MAX_HEIGHT)
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            columns.forEach { column ->
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    column.forEach { group -> SettingList(LocalStrings.current.settingGroup(group), groups.getValue(group)) }
                }
            }
        }
    }
}

/** Deals the groups in order, each to the column that is shortest so far. */
private fun columns(groups: Map<SettingGroup, List<Setting>>, count: Int): List<List<SettingGroup>> {
    val columns = List(count) { mutableListOf<SettingGroup>() }
    for (group in groups.keys) {
        // A heading and the gap above it take about as much room as two rows.
        columns.minBy { column -> column.sumOf { groups.getValue(it).size + 2 } } += group
    }
    return columns
}

@Composable
private fun SettingList(heading: String, settings: List<Setting>) {
    Column {
        Text(heading, Modifier.padding(vertical = 4.dp), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
        HorizontalDivider(Modifier.padding(bottom = 2.dp))
        settings.forEach { SettingRow(it) }
    }
}

@Composable
private fun SettingRow(setting: Setting) {
    Row(Modifier.fillMaxWidth().heightIn(min = 22.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            setting.name,
            Modifier.width(SETTING_NAME_WIDTH).padding(end = 8.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        SelectionContainer(Modifier.weight(1f, fill = false)) {
            Text(
                setting.value,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Medium,
                color = valueColor(setting.type),
            )
        }
        setting.default?.let {
            Text(
                LocalStrings.current.defaultValue(it),
                Modifier
                    .padding(start = 8.dp)
                    .background(MaterialTheme.colorScheme.tertiaryContainer, RoundedCornerShape(4.dp))
                    .padding(horizontal = 5.dp, vertical = 1.dp),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
                maxLines = 1,
            )
        }
    }
}
