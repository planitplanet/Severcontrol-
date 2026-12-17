package com.severcontrol.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
fun AddonsScreen(vm: AppViewModel) {
    val addons by vm.installedAddons.collectAsState()
    val cmds by vm.commands.collectAsState()
    val log by vm.addonLog.collectAsState()
    val result by vm.addonResult.collectAsState()
    var repo by remember { mutableStateOf("") }
    var removing by remember { mutableStateOf<String?>(null) }
    var pendingEnable by remember { mutableStateOf<com.severcontrol.addons.AddonManifest?>(null) }
    var showLog by remember { mutableStateOf(false) }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Text("Install from GitHub", style = MaterialTheme.typography.titleMedium)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(repo, { repo = it }, label = { Text("owner/repo") }, singleLine = true, modifier = Modifier.weight(1f))
                Button({ vm.installAddon(repo); repo = "" }, enabled = Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+").matches(repo.trim())) { Text("Install") }
            }
            Text("The repo needs manifest.json and main.js at its root. New add-ons are off until you enable them. Add-ons run in a sandbox and only get the permissions their manifest lists (servers, resources, network).", style = MaterialTheme.typography.labelSmall)
        }
        if (addons.isEmpty()) item { Text("No add-ons installed.", Modifier.padding(top = 8.dp)) }
        items(addons, key = { it.id }) { a ->
            var on by remember(a.id) { mutableStateOf(vm.addonEnabled(a.id)) }
            Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) { Text("${a.name}  ${a.version}", style = MaterialTheme.typography.titleSmall); if (a.description.isNotBlank()) Text(a.description, style = MaterialTheme.typography.bodySmall) }
                    Switch(on, { want -> if (want) pendingEnable = a else { on = false; vm.setAddon(a.id, false) } })
                    IconButton({ removing = a.id }) { Icon(Icons.Default.Delete, "Remove") }
                }
                Text(if (a.permissions.isEmpty()) "No permissions" else "Permissions: ${a.permissions.joinToString()}" + if (a.hosts.isNotEmpty()) " · hosts: ${a.hosts.joinToString()}" else "", style = MaterialTheme.typography.labelSmall)
                if (on) cmds.filter { it.addonId == a.id }.forEach { c -> TextButton({ vm.runCommand(c) }) { Icon(Icons.Default.PlayArrow, null); Spacer(Modifier.width(4.dp)); Text(c.title) } }
            } }
        }
        item { TextButton({ showLog = !showLog }) { Text(if (showLog) "Hide log" else "Show log (${log.size})") }
            if (showLog) Text(log.takeLast(30).joinToString("\n").ifBlank { "Empty" }, style = MaterialTheme.typography.labelSmall) }
    }

    pendingEnable?.let { a -> AlertDialog({ pendingEnable = null }, title = { Text("Enable ${a.name}?") },
        text = { Text(if (a.permissions.isEmpty()) "It asks for no permissions." else "It asks for: ${a.permissions.joinToString()}" + (if (a.hosts.isNotEmpty()) "\nNetwork hosts: ${a.hosts.joinToString()}" else "") + "\n\nOnly enable add-ons whose code you trust.") },
        confirmButton = { TextButton({ vm.setAddon(a.id, true); pendingEnable = null }) { Text("Enable") } },
        dismissButton = { TextButton({ pendingEnable = null }) { Text("Cancel") } }) }
    removing?.let { id -> AlertDialog({ removing = null }, title = { Text("Remove add-on?") }, text = { Text(id) },
        confirmButton = { TextButton({ vm.removeAddon(id); removing = null }) { Text("Remove") } }, dismissButton = { TextButton({ removing = null }) { Text("Cancel") } }) }
    result?.let { (title, out) -> AlertDialog(vm::dismissAddonResult, title = { Text(title) }, text = { Text(out) }, confirmButton = { TextButton(vm::dismissAddonResult) { Text("OK") } }) }
}
