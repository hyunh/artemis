package hyunh.artemis.layout

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp

/**
 * Compose만으로 된 레이아웃 시나리오 화면.
 *
 * semantics 표본(contentDescription, testTag, role, 병합), 목록 위에 겹친 FAB, 아주 작은 요소, 스크롤로 밖에 나간
 * 요소를 보여 주고, 별도 창(Dialog, ModalBottomSheet, DropdownMenu)을 띄울 수 있다.
 */
class ComposeLayoutActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                ComposeLayoutScreen()
            }
        }
    }
}

private const val LIST_ROWS = 40
private const val CHIPS = 12

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ComposeLayoutScreen() {
    var showDialog by remember { mutableStateOf(false) }
    var showSheet by remember { mutableStateOf(false) }

    Scaffold(
        floatingActionButton = {
            // 목록 위에 겹쳐 그려지는 요소. 아래 행과 영역이 겹친다.
            FloatingActionButton(onClick = {}, modifier = Modifier.testTag("fab")) {
                Text("+")
            }
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.testTag("list"),
            contentPadding = padding,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Text(
                    "Compose screen",
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.padding(horizontal = 16.dp).semantics { heading() },
                )
            }
            item { SemanticsSamples() }
            item { OverlapAndTiny() }
            item { ScrolledOutRow() }
            item {
                WindowButtons(onDialog = { showDialog = true }, onSheet = { showSheet = true })
            }
            items(LIST_ROWS) { index ->
                Text(
                    "Row $index",
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .background(if (index % 2 == 0) Color(0xFFE8EAF6) else Color(0xFFC5CAE9))
                        .padding(12.dp)
                        .testTag("row_$index"),
                )
            }
        }
    }

    if (showDialog) {
        AlertDialog(
            onDismissRequest = { showDialog = false },
            confirmButton = { TextButton(onClick = { showDialog = false }) { Text("Close") } },
            title = { Text("Compose dialog") },
            text = { Text("A separate window on top of the activity.") },
            modifier = Modifier.testTag("dialog"),
        )
    }
    if (showSheet) {
        ModalBottomSheet(onDismissRequest = { showSheet = false }, modifier = Modifier.testTag("sheet")) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Bottom sheet", style = MaterialTheme.typography.titleMedium)
                Text("A separate window. Swipe down or tap outside to close.")
                Button(onClick = { showSheet = false }) { Text("Close") }
            }
        }
    }
}

/** contentDescription·testTag·role·stateDescription·heading과, 자손을 병합하는 노드의 표본. */
@Composable
private fun SemanticsSamples() {
    var checked by remember { mutableStateOf(true) }
    var switched by remember { mutableStateOf(false) }
    var selected by remember { mutableIntStateOf(0) }

    Column(
        modifier = Modifier.padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("Semantics", style = MaterialTheme.typography.titleMedium)

        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            // 그림 대신 색 상자. contentDescription만 있고 글자는 없다.
            Box(
                Modifier
                    .size(40.dp)
                    .background(Color(0xFF7E57C2))
                    .semantics { contentDescription = "Avatar" },
            )
            Text("testTag = greeting", modifier = Modifier.testTag("greeting"))
        }

        // 행 전체가 하나의 체크박스로 병합된다(toggleable은 자손을 병합한다).
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .toggleable(value = checked, role = Role.Checkbox, onValueChange = { checked = it })
                .testTag("merged_checkbox_row"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(checked = checked, onCheckedChange = null)
            Text("Merged checkbox row")
        }

        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Switch(
                checked = switched,
                onCheckedChange = { switched = it },
                modifier = Modifier.semantics { stateDescription = if (switched) "On" else "Off" },
            )
            Text("Switch with stateDescription")
        }

        // 버튼 안의 글자는 버튼에 병합된다.
        Button(onClick = {}, modifier = Modifier.testTag("merged_button")) { Text("Merged button") }

        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            listOf("Tab A", "Tab B").forEachIndexed { index, label ->
                Row(
                    modifier = Modifier.selectable(selected = selected == index, role = Role.Tab, onClick = { selected = index }),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = selected == index, onClick = null)
                    Text(label)
                }
            }
        }
    }
}

/** 형제끼리 겹친 상자와 1dp짜리 아주 작은 상자. */
@Composable
private fun OverlapAndTiny() {
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Overlap and tiny", style = MaterialTheme.typography.titleMedium)
        Box(
            Modifier
                .fillMaxWidth()
                .height(120.dp)
                .background(Color(0xFFF5F5F5)),
        ) {
            Box(
                Modifier
                    .offset(16.dp, 16.dp)
                    .size(160.dp, 80.dp)
                    .background(Color(0xFF90CAF9))
                    .testTag("overlap_back"),
            )
            Box(
                Modifier
                    .offset(96.dp, 32.dp)
                    .size(160.dp, 80.dp)
                    .background(Color(0xFFF48FB1))
                    .testTag("overlap_front"),
            )
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .offset((-24).dp, (-24).dp)
                    .size(1.dp)
                    .background(Color(0xFFD32F2F))
                    .testTag("tiny"),
            )
        }
    }
}

/** 가로로 스크롤되는 줄. 오른쪽 항목은 화면 밖에 있지만 컴포지션에는 남아 있다. */
@Composable
private fun ScrolledOutRow() {
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Scrolled out", style = MaterialTheme.typography.titleMedium)
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()).testTag("chips"),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            repeat(CHIPS) { index ->
                Text(
                    "Chip $index",
                    modifier = Modifier
                        .background(Color(0xFFE0F2F1))
                        .padding(horizontal = 24.dp, vertical = 12.dp)
                        .testTag("chip_$index"),
                )
            }
        }
    }
}

@Composable
private fun WindowButtons(onDialog: () -> Unit, onSheet: () -> Unit) {
    var menuOpen by remember { mutableStateOf(false) }
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Separate windows", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onDialog) { Text("Dialog") }
            OutlinedButton(onClick = onSheet) { Text("Bottom sheet") }
            Box {
                OutlinedButton(onClick = { menuOpen = true }) { Text("Menu") }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(text = { Text("First item") }, onClick = { menuOpen = false })
                    DropdownMenuItem(text = { Text("Second item") }, onClick = { menuOpen = false })
                }
            }
        }
    }
}
