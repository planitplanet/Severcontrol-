package com.severcontrol.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.severcontrol.data.TaskInfo

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TaskLogScreen(vm: AppViewModel, t: TaskInfo, snack: SnackbarHostState) {
    BackHandler { vm.showTask(null) }
    val lines by vm.taskLines.collectAsState(); val state by vm.taskState.collectAsState()
    val list = rememberLazyListState()
    LaunchedEffect(lines.size) { if (lines.isNotEmpty()) list.scrollToItem(lines.lastIndex) }
    Scaffold(snackbarHost = { SnackbarHost(snack) }, topBar = {
        TopAppBar(title = { Column { Text(t.type); Text("${t.node} · ${state.ifBlank { "loading" }}", style = MaterialTheme.typography.labelSmall) } },
            navigationIcon = { IconButton({ vm.showTask(null) }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            actions = { if (state == "running") IconButton({ vm.stopTask(t) }) { Icon(Icons.Default.Stop, "Stop task") } })
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            if (state == "running") LinearProgressIndicator(Modifier.fillMaxWidth())
            else if (state.isNotBlank() && state != "OK") Text(state, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(12.dp))
            LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(12.dp)) {
                items(lines.size) { i -> Text(lines[i], style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace)) }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NodeDetailScreen(vm: AppViewModel, node: String, snack: SnackbarHostState) {
    BackHandler { vm.openNode(null) }
    val loading by vm.loading.collectAsState()
    val log by vm.syslog.collectAsState(); val svcs by vm.services.collectAsState()
    var tab by remember { mutableIntStateOf(0) }
    var confirm by remember { mutableStateOf<Pair<String, String>?>(null) }
    Scaffold(snackbarHost = { SnackbarHost(snack) }, topBar = {
        TopAppBar(title = { Text(node) }, navigationIcon = { IconButton({ vm.openNode(null) }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            actions = { IconButton(vm::loadNode) { Icon(Icons.Default.Refresh, "Refresh") } })
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            TabRow(tab) { listOf("Services", "Syslog").forEachIndexed { i, t -> Tab(tab == i, { tab = i }, text = { Text(t) }) } }
            if (tab == 0) LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(svcs, key = { it.id }) { s ->
                    Card(Modifier.fillMaxWidth()) { Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        StatusDot(s.state); Spacer(Modifier.width(8.dp))
                        Column(Modifier.weight(1f)) { Text(s.name, style = MaterialTheme.typography.titleSmall); Text(s.description, style = MaterialTheme.typography.labelSmall) }
                        if (s.state == "running") { IconButton({ confirm = s.id to "restart" }) { Icon(Icons.Default.RestartAlt, "Restart") }; IconButton({ confirm = s.id to "stop" }) { Icon(Icons.Default.Stop, "Stop") } }
                        else IconButton({ vm.serviceAction(s.id, "start") }) { Icon(Icons.Default.PlayArrow, "Start") }
                    } }
                }
                if (svcs.isEmpty()) item { Text("No services loaded.") }
            } else LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp)) {
                items(log.size) { i -> Text(log[i], style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace)) }
            }
        }
    }
    confirm?.let { (id, a) -> AlertDialog({ confirm = null }, title = { Text("${a.replaceFirstChar { it.uppercase() }} $id on $node?") },
        text = { Text("Stopping or restarting a Proxmox service can interrupt guests, the web UI or this app's connection.") },
        confirmButton = { TextButton({ vm.serviceAction(id, a); confirm = null }) { Text("Yes") } }, dismissButton = { TextButton({ confirm = null }) { Text("Cancel") } }) }
}
