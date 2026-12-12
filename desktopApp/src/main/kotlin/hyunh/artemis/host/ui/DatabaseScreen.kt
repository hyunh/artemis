package hyunh.artemis.host.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import hyunh.artemis.host.storage.database.DatabaseActions
import hyunh.artemis.host.storage.database.DatabaseState

/** The database screen: the app's databases and tables on the left, the selected table's rows, and a row's values. */
@Composable
fun DatabaseScreen(state: DatabaseState, actions: DatabaseActions, panes: PaneWidths, modifier: Modifier = Modifier) {
    val strings = LocalStrings.current
    StorageScreen(
        header = state.header,
        onRefresh = actions::refresh,
        panes = panes,
        list = { StorageNotice(strings.noDatabases) },
        detail = { DetailPlaceholder(strings.noRowSelected) },
        modifier = modifier,
    ) {
        StorageNotice(strings.selectTable)
    }
}
