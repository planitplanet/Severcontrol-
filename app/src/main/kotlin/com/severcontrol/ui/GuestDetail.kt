package com.severcontrol.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.severcontrol.backend.*
import com.severcontrol.data.Resource
import java.text.DateFormat
import java.util.Date

class ChartSeries(val label: String, val color: Color, val values: List<Double>)

/** Pure helper so it can be unit-tested: scales values to 0..1, skipping NaN gaps. */
fun chartRange(series: List<ChartSeries>): Pair<Double, Double> {
    val all = series.flatMap { it.values }.filter { !it.isNaN() }
    if (all.isEmpty()) return 0.0 to 1.0
    val max = all.max(); return 0.0 to if (max <= 0.0) 1.0 else max
}

@Composable
fun LineChart(title: String, series: List<ChartSeries>, fmt: (Double) -> String, modifier: Modifier = Modifier) {
    val (lo, hi) = chartRange(series)
    Column(modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Row { Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f)); Text("max ${fmt(hi)}", style = MaterialTheme.typography.labelSmall) }
        val grid = MaterialTheme.colorScheme.outlineVariant
        Canvas(Modifier.fillMaxWidth().height(90.dp)) {
            drawLine(grid, Offset(0f, size.height), Offset(size.width, size.height)); drawLine(grid, Offset(0f, 0f), Offset(size.width, 0f))
            series.forEach { s ->
                val n = s.values.size; if (n < 2) return@forEach
                val path = Path(); var pen = false
                s.values.forEachIndexed { i, v ->
                    if (v.isNaN()) { pen = false; return@forEachIndexed }
                    val x = size.width * i / (n - 1); val y = size.height - (size.height * ((v - lo) / (hi - lo))).toFloat()
                    if (!pen) { path.moveTo(x, y); pen = true } else path.lineTo(x, y)
                }
                drawPath(path, s.color, style = Stroke(width = 3f))
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { series.forEach { Text("● ${it.label}", color = it.color, style = MaterialTheme.typography.labelSmall) } }
    }
}

private fun rate(b: Double) = fmtBytes(b.toLong()) + "/s"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GuestDetailScreen(vm: AppViewModel, guest: Resource, snack: SnackbarHostState) {
    BackHandler { vm.openGuest(null) }
    val loading by vm.loading.collectAsState()
    var tab by remember { mutableIntStateOf(0) }
    val titles = listOf("Overview", "Snapshots", "Backups", "Config")
    var dialog by remember { mutableStateOf<String?>(null) }
    Scaffold(snackbarHost = { SnackbarHost(snack) }, topBar = {
        TopAppBar(title = { Column { Text(guest.name); Text("${guest.kind.uppercase()} ${guest.vmid} · ${guest.node}", style = MaterialTheme.typography.labelSmall) } },
            navigationIcon = { IconButton({ vm.openGuest(null) }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            actions = { IconButton(vm::loadDetail) { Icon(Icons.Default.Refresh, "Refresh") } })
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            ScrollableTabRow(tab, edgePadding = 8.dp) { titles.forEachIndexed { i, t -> Tab(tab == i, { tab = i }, text = { Text(t) }) } }
            when (tab) {
                0 -> Overview(vm, guest) { dialog = it }
                1 -> Snapshots(vm) { dialog = it }
                2 -> Backups(vm) { dialog = it }
                3 -> ConfigTab(vm)
            }
        }
    }
    GuestDialogs(vm, guest, dialog) { dialog = null }
}

@Composable
private fun Overview(vm: AppViewModel, g: Resource, open: (String) -> Unit) {
    val pts by vm.rrd.collectAsState(); val tf by vm.timeframe.collectAsState()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatusDot(g.status); Text(g.status.ifBlank { "unknown" }, style = MaterialTheme.typography.titleMedium)
                if (g.running) Text("up ${g.uptime / 3600}h ${g.uptime / 60 % 60}m", style = MaterialTheme.typography.labelMedium)
            }
            if (g.running) { LinearProgressIndicator(progress = { g.cpu.toFloat().coerceIn(0f, 1f) }, Modifier.fillMaxWidth().padding(top = 8.dp)); Text("CPU ${"%.1f".format(g.cpu * 100)}%", style = MaterialTheme.typography.labelSmall) }
            UsageBar("Memory", g.mem, g.maxMem); UsageBar("Disk", g.disk, g.maxDisk)
            Row(Modifier.padding(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (g.running) { Button({ vm.guestAction(g, "shutdown") }) { Text("Shutdown") }; OutlinedButton({ vm.guestAction(g, "reboot") }) { Text("Reboot") }; OutlinedButton({ vm.guestAction(g, "stop") }) { Text("Force stop") } }
                else Button({ vm.guestAction(g, "start") }) { Text("Start") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { OutlinedButton({ open("clone") }) { Text("Clone") }; OutlinedButton({ open("migrate") }) { Text("Migrate") } }
            Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("hour" to "1 h", "day" to "1 d", "week" to "1 w", "month" to "1 mo").forEach { (k, l) -> FilterChip(tf == k, { vm.setTimeframe(k) }, { Text(l) }) }
            }
        }
        if (pts.size >= 2) {
            item { LineChart("CPU", listOf(ChartSeries("cpu %", Color(0xFFFFB77C), pts.map { if (it.cpu.isNaN()) Double.NaN else it.cpu * 100 })), { "%.0f%%".format(it) }) }
            item { LineChart("Memory", listOf(ChartSeries("used", Color(0xFF9ECAFF), pts.map { it.mem }), ChartSeries("total", Color(0xFF666666), pts.map { it.maxMem })), { fmtBytes(it.toLong()) }) }
            item { LineChart("Network", listOf(ChartSeries("in", Color(0xFF4CAF50), pts.map { it.netIn }), ChartSeries("out", Color(0xFFE57000), pts.map { it.netOut })), ::rate) }
            item { LineChart("Disk I/O", listOf(ChartSeries("read", Color(0xFF9ECAFF), pts.map { it.diskRead }), ChartSeries("write", Color(0xFFF44336), pts.map { it.diskWrite })), ::rate) }
        } else item { Text("No chart data yet.", Modifier.padding(top = 16.dp)) }
    }
}

@Composable
private fun Snapshots(vm: AppViewModel, open: (String) -> Unit) {
    val snaps by vm.snapshots.collectAsState()
    var confirm by remember { mutableStateOf<Pair<String, String>?>(null) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { Button({ open("snapshot") }) { Icon(Icons.Default.Add, null); Text("Take snapshot") } }
        items(snaps, key = { it.name }) { s ->
            Card(Modifier.fillMaxWidth()) { Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(s.name + if (s.vmstate) " (with RAM)" else "", style = MaterialTheme.typography.titleSmall)
                    Text(DateFormat.getDateTimeInstance().format(Date(s.time * 1000)) + if (s.parent.isNotBlank()) " · after ${s.parent}" else "", style = MaterialTheme.typography.labelSmall)
                    if (s.description.isNotBlank()) Text(s.description, style = MaterialTheme.typography.bodySmall)
                }
                IconButton({ confirm = "rollback" to s.name }) { Icon(Icons.Default.Restore, "Roll back") }
                IconButton({ confirm = "delete" to s.name }) { Icon(Icons.Default.Delete, "Delete") }
            } }
        }
        if (snaps.isEmpty()) item { Text("No snapshots.") }
    }
    confirm?.let { (a, n) -> AlertDialog({ confirm = null },
        title = { Text(if (a == "rollback") "Roll back to $n?" else "Delete snapshot $n?") },
        text = { Text(if (a == "rollback") "The guest's current state is discarded and replaced by this snapshot." else "This can't be undone.") },
        confirmButton = { TextButton({ if (a == "rollback") vm.rollback(n) else vm.deleteSnapshot(n); confirm = null }) { Text(if (a == "rollback") "Roll back" else "Delete") } },
        dismissButton = { TextButton({ confirm = null }) { Text("Cancel") } }) }
}

@Composable
private fun Backups(vm: AppViewModel, open: (String) -> Unit) {
    val list by vm.backups.collectAsState(); val storages by vm.backupStorages.collectAsState()
    var del by remember { mutableStateOf<Backup?>(null) }
    var restore by remember { mutableStateOf<Backup?>(null) }
    val guest = vm.detail.collectAsState().value
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { Button({ open("backup") }, enabled = storages.isNotEmpty()) { Icon(Icons.Default.Backup, null); Text("Back up now") }
            if (storages.isEmpty()) Text("No storage with backup content on this node.", style = MaterialTheme.typography.labelSmall) }
        items(list, key = { it.volid }) { b ->
            Card(Modifier.fillMaxWidth()) { Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(DateFormat.getDateTimeInstance().format(Date(b.time * 1000)), style = MaterialTheme.typography.titleSmall)
                    Text("${b.storage} · ${fmtBytes(b.size)} · ${b.format}", style = MaterialTheme.typography.labelSmall)
                }
                IconButton({ restore = b }) { Icon(Icons.Default.Restore, "Restore") }
                IconButton({ del = b }) { Icon(Icons.Default.Delete, "Delete") }
            } }
        }
        if (list.isEmpty()) item { Text("No backups for this guest.") }
    }
    restore?.let { b -> var asNew by remember(b) { mutableStateOf(true) }
        AlertDialog({ restore = null }, title = { Text("Restore backup") }, text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(DateFormat.getDateTimeInstance().format(Date(b.time * 1000)) + " · " + fmtBytes(b.size))
            Row { FilterChip(asNew, { asNew = true }, { Text("As a new guest") }); Spacer(Modifier.width(8.dp)); FilterChip(!asNew, { asNew = false }, { Text("Over this guest") }) }
            if (asNew) Text("Creates a new guest with the next free ID. Nothing existing is changed.")
            else Text("This REPLACES ${guest?.name ?: "the guest"}'s disks and settings with the backup. Changes made since are lost. The guest must be stopped.", color = MaterialTheme.colorScheme.error) } },
            confirmButton = { TextButton({ vm.restore(b, asNew, null); restore = null }) { Text(if (asNew) "Restore as new" else "Replace guest") } },
            dismissButton = { TextButton({ restore = null }) { Text("Cancel") } }) }
    del?.let { b -> AlertDialog({ del = null }, title = { Text("Delete this backup?") }, text = { Text(b.volid) },
        confirmButton = { TextButton({ vm.deleteBackup(b); del = null }) { Text("Delete") } }, dismissButton = { TextButton({ del = null }) { Text("Cancel") } }) }
}

@Composable
private fun ConfigTab(vm: AppViewModel) {
    val cfg by vm.guestConfig.collectAsState()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp)) {
        items(cfg, key = { it.first }) { (k, v) -> Row(Modifier.padding(vertical = 3.dp)) { Text(k, Modifier.weight(0.35f), style = MaterialTheme.typography.labelMedium); Text(v, Modifier.weight(0.65f), style = MaterialTheme.typography.bodySmall) } }
        if (cfg.isEmpty()) item { Text("No config loaded.") }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GuestDialogs(vm: AppViewModel, g: Resource, which: String?, close: () -> Unit) {
    val nodes = vm.nodes; val storages by vm.backupStorages.collectAsState()
    when (which) {
        "snapshot" -> { var n by remember { mutableStateOf("") }; var d by remember { mutableStateOf("") }; var ram by remember { mutableStateOf(false) }
            AlertDialog(close, title = { Text("Take snapshot") }, text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(n, { n = it }, label = { Text("Name") }, singleLine = true); OutlinedTextField(d, { d = it }, label = { Text("Description") })
                if (g.kind == "qemu" && g.running) Row(verticalAlignment = Alignment.CenterVertically) { Switch(ram, { ram = it }); Spacer(Modifier.width(8.dp)); Text("Include RAM") } } },
                confirmButton = { TextButton({ vm.snapshot(n.trim(), d.trim(), ram); close() }, enabled = n.isNotBlank()) { Text("Take") } }, dismissButton = { TextButton(close) { Text("Cancel") } }) }
        "clone" -> { var name by remember { mutableStateOf("") }; var full by remember { mutableStateOf(true) }; var target by remember { mutableStateOf(g.node) }
            AlertDialog(close, title = { Text("Clone ${g.name}") }, text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text(if (g.kind == "lxc") "Hostname" else "Name") }, singleLine = true)
                Row(verticalAlignment = Alignment.CenterVertically) { Switch(full, { full = it }); Spacer(Modifier.width(8.dp)); Text(if (full) "Full clone" else "Linked clone") }
                if (nodes.size > 1) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { nodes.forEach { FilterChip(target == it, { target = it }, { Text(it) }) } } } },
                confirmButton = { TextButton({ vm.clone(name.trim(), full, target); close() }) { Text("Clone") } }, dismissButton = { TextButton(close) { Text("Cancel") } }) }
        "migrate" -> { var target by remember { mutableStateOf(nodes.firstOrNull { it != g.node } ?: "") }
            AlertDialog(close, title = { Text("Migrate ${g.name}") }, text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (nodes.size < 2) Text("This server has only one node.") else {
                    Text(if (g.running) (if (g.kind == "qemu") "Live migration." else "The container is restarted on the target.") else "Offline migration.")
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { nodes.filter { it != g.node }.forEach { FilterChip(target == it, { target = it }, { Text(it) }) } } } } },
                confirmButton = { TextButton({ vm.migrate(target); close() }, enabled = target.isNotBlank()) { Text("Migrate") } }, dismissButton = { TextButton(close) { Text("Cancel") } }) }
        "backup" -> { var st by remember { mutableStateOf(storages.firstOrNull() ?: "") }; var mode by remember { mutableStateOf("snapshot") }
            AlertDialog(close, title = { Text("Back up ${g.name}") }, text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Storage"); Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { storages.forEach { FilterChip(st == it, { st = it }, { Text(it) }) } }
                Text("Mode"); Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { listOf("snapshot", "suspend", "stop").forEach { FilterChip(mode == it, { mode = it }, { Text(it) }) } } } },
                confirmButton = { TextButton({ vm.backupNow(st, mode); close() }, enabled = st.isNotBlank()) { Text("Start") } }, dismissButton = { TextButton(close) { Text("Cancel") } }) }
    }
}
