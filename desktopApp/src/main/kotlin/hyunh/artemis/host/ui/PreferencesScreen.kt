package hyunh.artemis.host.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import hyunh.artemis.host.storage.preferences.PreferencesActions
import hyunh.artemis.host.storage.preferences.PreferencesState

/**
 * The preferences screen: the app's DataStore and SharedPreferences files on the left, the selected file's keys and
 * values, and a value in full.
 */
@Composable
fun PreferencesScreen(state: PreferencesState, actions: PreferencesActions, panes: PaneWidths, modifier: Modifier = Modifier) {
    val strings = LocalStrings.current
    StorageScreen(
        header = state.header,
        onRefresh = actions::refresh,
        panes = panes,
        list = { StorageNotice(strings.noPreferenceFiles) },
        detail = { DetailPlaceholder(strings.noKeySelected) },
        modifier = modifier,
    ) {
        StorageNotice(strings.selectPreferenceFile)
    }
}
