package com.severcontrol.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.background
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.severcontrol.data.*
import java.text.DateFormat
import java.util.Date

fun fmtBytes(b: Long): String {
    if (b <= 0) return "0 B"
    val u = arrayOf("B", "KB", "MB", "GB", "TB"); var v = b.toDouble(); var i = 0
    while (v >= 1024 && i < u.lastIndex) { v /= 1024; i++ }
    return "%.1f %s".format(v, u[i])
}

@Composable fun StatusDot(status: String) {
    val c = when (status.lowercase()) { "running", "online", "available", "online " -> Running; "stopped", "offline" -> Stopped; else -> if (status.isBlank()) Stopped else Color(0xFFFFB300) }
    Box(Modifier.size(10.dp).background(c, CircleShape))
}

@Composable fun UsageBar(label: String, used: Long, max: Long) {
    if (max <= 0) return
    Column(Modifier.padding(top = 6.dp)) {
        Text("$label  ${fmtBytes(used)} / ${fmtBytes(max)}", style = MaterialTheme.typography.labelSmall)
        LinearProgressIndicator(progress = { (used.toFloat() / max).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
fun DashboardScreen(vm: AppViewModel) {
    val res by vm.resources.collectAsState()
    val guests = res.filter { it.isGuest }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Stat("Running", guests.count { it.running }.toString(), Modifier.weight(1f))
                Stat("Stopped", guests.count { !it.running }.toString(), Modifier.weight(1f))
                Stat("Items", res.size.toString(), Modifier.weight(1f))
            }
        }
        items(res.filter { !it.isGuest }, key = { it.id }) { r ->
            Card(Modifier.fillMaxWidth().clickable(enabled = r.kind == "node" && vm.active?.type == ServerType.PROXMOX) { vm.openNode(r.name) }) { Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatusDot(r.status); Text(r.name, style = MaterialTheme.typography.titleMedium); Spacer(Modifier.weight(1f)); Text(r.kind, style = MaterialTheme.typography.labelSmall)
                }
                if (r.kind == "node") LinearProgressIndicator(progress = { r.cpu.toFloat().coerceIn(0f, 1f) }, Modifier.fillMaxWidth().padding(top = 8.dp))
                UsageBar("Memory", r.mem, r.maxMem); UsageBar(if (r.kind == "pool") "Used" else "Disk", r.disk, r.maxDisk)
            } }
        }
        if (res.isEmpty()) item { Text("Nothing to show yet. Pull refresh at the top.", style = MaterialTheme.typography.bodyMedium) }
    }
}

@Composable private fun Stat(label: String, value: String, mod: Modifier) =
    Card(mod) { Column(Modifier.padding(12.dp)) { Text(value, style = MaterialTheme.typography.headlineSmall); Text(label, style = MaterialTheme.typography.labelMedium) } }

@Composable
fun GuestsScreen(vm: AppViewModel) {
    val res by vm.resources.collectAsState()
    val type = vm.active?.type
    var filter by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf<Pair<Resource, String>?>(null) }
    val list = res.filter { (it.isGuest || it.kind == "service") && (filter.isBlank() || it.name.contains(filter, true) || it.vmid?.toString() == filter) }
    Column(Modifier.fillMaxSize()) {
        OutlinedTextField(filter, { filter = it }, Modifier.fillMaxWidth().padding(16.dp, 8.dp), singleLine = true,
            leadingIcon = { Icon(Icons.Default.Search, null) }, placeholder = { Text("Filter by name or ID") })
        LazyColumn(contentPadding = PaddingValues(16.dp, 0.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(list, key = { it.id }) { r ->
                Card(Modifier.fillMaxWidth().clickable(enabled = r.isGuest && type == ServerType.PROXMOX) { vm.openGuest(r) }) { Column(Modifier.padding(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        StatusDot(r.status)
                        Column(Modifier.weight(1f)) {
                            Text(r.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(listOfNotNull(r.vmid?.let { "${r.kind.uppercase()} $it" }, r.node).joinToString(" · "), style = MaterialTheme.typography.labelSmall)
                        }
                        if (r.running) {
                            IconButton({ confirm = r to "shutdown" }) { Icon(Icons.Default.PowerSettingsNew, "Shutdown") }
                            if (r.isGuest) IconButton({ confirm = r to "reboot" }) { Icon(Icons.Default.RestartAlt, "Reboot") }
                        } else IconButton({ vm.guestAction(r, "start") }) { Icon(Icons.Default.PlayArrow, "Start") }
                    }
                    if (r.running && r.isGuest) { UsageBar("Memory", r.mem, r.maxMem) }
                } }
            }
        }
    }
    confirm?.let { (r, a) ->
        AlertDialog(onDismissRequest = { confirm = null },
            title = { Text("${a.replaceFirstChar { it.uppercase() }} ${r.name}?") },
            confirmButton = { TextButton({ vm.guestAction(r, if (type == ServerType.TRUENAS) "stop" else a); confirm = null }) { Text("Yes") } },
            dismissButton = { TextButton({ confirm = null }) { Text("Cancel") } })
    }
}

@Composable
fun TasksScreen(vm: AppViewModel) {
    val tasks by vm.tasks.collectAsState()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(tasks, key = { it.id }) { t ->
            Card(Modifier.fillMaxWidth().clickable { vm.showTask(t) }) { Column(Modifier.padding(12.dp)) {
                Text("${t.type} · ${t.node}", style = MaterialTheme.typography.titleSmall)
                Text("${t.user} · ${DateFormat.getDateTimeInstance().format(Date(t.start * 1000))} · ${t.status}", style = MaterialTheme.typography.labelSmall)
            } }
        }
        if (tasks.isEmpty()) item { Text("No tasks (this server type may not report them).") }
    }
}

@Composable
fun FilesScreen(vm: AppViewModel) {
    val src by vm.fileSource.collectAsState()
    val path by vm.filePath.collectAsState()
    val entries by vm.entries.collectAsState()
    val res by vm.resources.collectAsState()
    var menu by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<FileEntry?>(null) }
    var del by remember { mutableStateOf<FileEntry?>(null) }
    var newDir by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<FileEntry?>(null) }
    val text by vm.textFile.collectAsState()
    val saver = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("*/*")) { u -> u?.let { pending?.let { e -> vm.download(e, u) } } }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val picker = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { u ->
        u?.let { val n = ctx.contentResolver.query(it, null, null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(c.getColumnIndexOrThrow("_display_name")) else null } ?: "upload"; vm.upload(it, n) }
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(16.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton({ menu = true }) { Text(src?.label ?: "Choose location"); Icon(Icons.Default.ArrowDropDown, null) }
            DropdownMenu(menu, { menu = false }) { vm.sourcesFor().forEach { s -> DropdownMenuItem({ Text(s.label) }, { menu = false; vm.openSource(s) }) } }
            Spacer(Modifier.weight(1f))
            if (src != null) IconButton(vm::refreshFiles) { Icon(Icons.Default.Refresh, "Refresh files") }
            if (src != null && (vm.caps.mkdir || vm.caps.upload)) {
                if (vm.caps.mkdir) IconButton({ newDir = true }) { Icon(Icons.Default.CreateNewFolder, "New folder") }
                if (vm.caps.upload) IconButton({ picker.launch(arrayOf("*/*")) }) { Icon(Icons.Default.Upload, "Upload") }
            }
        }
        if (src != null) Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(vm::up, enabled = path != "/") { Icon(Icons.Default.ArrowUpward, "Up") }
            Text(path, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        } else Text("Pick where to browse: node storage, the node itself, or a container.", Modifier.padding(16.dp))
        LazyColumn(Modifier.fillMaxSize()) {
            items(entries, key = { it.path }) { e ->
                ListItem(
                    headlineContent = { Text(e.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = { if (!e.isDir) Text(fmtBytes(e.size)) },
                    leadingContent = { Icon(if (e.isDir) Icons.Default.Folder else Icons.Default.Description, null) },
                    trailingContent = { Row {
                        if (!e.isDir && vm.caps.edit) IconButton({ vm.openText(e) }) { Icon(Icons.Default.Edit, "View or edit") }
                        if (!e.isDir && vm.caps.download) IconButton({ pending = e; saver.launch(e.name) }) { Icon(Icons.Default.Download, "Download") }
                        if (vm.caps.rename) IconButton({ renaming = e }) { Icon(Icons.Default.DriveFileRenameOutline, "Rename") }
                        if (vm.caps.delete) IconButton({ del = e }) { Icon(Icons.Default.Delete, "Delete") }
                    } },
                    modifier = Modifier.clickable(enabled = e.isDir) { vm.cd(e.path) },
                )
            }
        }
    }
    del?.let { e -> AlertDialog({ del = null }, title = { Text("Delete ${e.name}?") }, text = { Text("This can't be undone.") },
        confirmButton = { TextButton({ vm.deleteFile(e); del = null }) { Text("Delete") } }, dismissButton = { TextButton({ del = null }) { Text("Cancel") } }) }
    if (newDir) { var n by remember { mutableStateOf("") }
        AlertDialog({ newDir = false }, title = { Text("New folder") }, text = { OutlinedTextField(n, { n = it }, singleLine = true) },
            confirmButton = { TextButton({ if (n.isNotBlank()) vm.mkdir(n.trim()); newDir = false }) { Text("Create") } }) }

    renaming?.let { e -> var n by remember(e) { mutableStateOf(e.name) }
        AlertDialog({ renaming = null }, title = { Text("Rename") }, text = { OutlinedTextField(n, { n = it }, singleLine = true) },
            confirmButton = { TextButton({ if (n.isNotBlank() && '/' !in n) vm.rename(e, n.trim()); renaming = null }) { Text("Rename") } },
            dismissButton = { TextButton({ renaming = null }) { Text("Cancel") } }) }
    text?.let { (e, content) -> var t by remember(e) { mutableStateOf(content) }
        AlertDialog({ vm.closeText() }, title = { Text(e.name) },
            text = { OutlinedTextField(t, { t = it }, Modifier.fillMaxWidth().heightIn(min = 240.dp, max = 420.dp), textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)) },
            confirmButton = { TextButton({ vm.saveText(e, t) }) { Text("Save") } },
            dismissButton = { TextButton({ vm.closeText() }) { Text("Close") } }) }
}
