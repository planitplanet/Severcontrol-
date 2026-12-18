package com.severcontrol.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp

enum class Tab(val label: String, val icon: ImageVector) {
    DASHBOARD("Dashboard", Icons.Default.Dashboard),
    GUESTS("VMs & CTs", Icons.Default.ViewList),
    TASKS("Tasks", Icons.Default.ListAlt),
    SHELL("Shell", Icons.Default.Terminal),
    FILES("Files", Icons.Default.Folder),
    ADDONS("Add-ons", Icons.Default.Extension),
    SETTINGS("Settings", Icons.Default.Settings),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppRoot(vm: AppViewModel) {
    val servers by vm.servers.collectAsState()
    val activeId by vm.activeId.collectAsState()
    val loading by vm.loading.collectAsState()
    val message by vm.message.collectAsState()
    var tab by remember { mutableStateOf(Tab.DASHBOARD) }
    var editing by remember { mutableStateOf<com.severcontrol.data.ServerConfig?>(null) }
    var adding by remember { mutableStateOf(false) }
    val snack = remember { SnackbarHostState() }
    LaunchedEffect(message) { message?.let { snack.showSnackbar(it); vm.toast(null) } }

    if (adding || editing != null || servers.isEmpty()) {
        ServerForm(vm, editing, onClose = { adding = false; editing = null }, canCancel = servers.isNotEmpty())
        return
    }
    val detail by vm.detail.collectAsState()
    val openTask by vm.openTask.collectAsState()
    val nodeDetail by vm.nodeDetail.collectAsState()
    if (openTask != null) { TaskLogScreen(vm, openTask!!, snack); return }
    if (nodeDetail != null) { NodeDetailScreen(vm, nodeDetail!!, snack); return }
    val layout = rememberLayoutInfo()
    if (detail != null && !layout.wide) { GuestDetailScreen(vm, detail!!, snack); return }
    val active = servers.firstOrNull { it.id == activeId } ?: servers.first()
    var menu by remember { mutableStateOf(false) }
    val address by vm.address.collectAsState()
    val offline by vm.offline.collectAsState()
    // Keep the dashboard live while the app is on screen.
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(activeId) {
        lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) { while (true) { kotlinx.coroutines.delay(15_000); vm.refreshQuiet() } }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snack) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        TextButton(onClick = { menu = true }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) { Text(active.name); Icon(Icons.Default.ArrowDropDown, null) }
                        address?.let { Text(it.substringAfter("://") + if (active.urls.size > 1) "  (${active.urls.indexOf(it) + 1} of ${active.urls.size})" else "", style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(start = 8.dp)) }
                    }
                    DropdownMenu(menu, { menu = false }) {
                        servers.forEach { s -> DropdownMenuItem({ Text("${s.name} · ${s.type.label}") }, { menu = false; vm.select(s.id) }) }
                    }
                },
                actions = { IconButton(vm::refresh) { Icon(Icons.Default.Refresh, "Refresh") } },
            )
        },
        bottomBar = {
            if (!layout.wide) NavigationBar { Tab.entries.forEach { t ->
                NavigationBarItem(tab == t, { tab = t }, { Icon(t.icon, t.label) }, label = { Text(t.label, maxLines = 1) })
            } }
        },
    ) { pad ->
      Row(Modifier.padding(pad).fillMaxSize()) {
        if (layout.wide) NavigationRail { Tab.entries.forEach { t ->
            NavigationRailItem(tab == t, { tab = t }, { Icon(t.icon, t.label) }, label = { Text(t.label, maxLines = 1) })
        } }
        BoxWithConstraints(Modifier.weight(1f).fillMaxHeight()) {
        val paneWidth = maxWidth
        Column(Modifier.fillMaxSize()) {
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            offline?.let { msg -> Surface(color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Can't reach the server: $msg", Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, maxLines = 2); TextButton(vm::refresh) { Text("Retry") }
                } } }
            when (tab) {
                Tab.DASHBOARD -> DashboardScreen(vm)
                Tab.GUESTS -> if (layout.wide) TwoPane(layout, paneWidth, { GuestsScreen(vm) }, {
                    if (detail != null) GuestDetailScreen(vm, detail!!, snack) else Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("Select a VM or container") } })
                    else GuestsScreen(vm)
                Tab.TASKS -> TasksScreen(vm)
                Tab.SHELL -> ShellScreen(vm)
                Tab.FILES -> FilesScreen(vm)
                Tab.ADDONS -> AddonsScreen(vm)
                Tab.SETTINGS -> SettingsScreen(vm, onAdd = { adding = true }, onEdit = { editing = it })
            }
        }
        }
      }
    }
}
