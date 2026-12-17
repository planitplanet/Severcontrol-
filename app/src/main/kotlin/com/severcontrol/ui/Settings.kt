package com.severcontrol.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.severcontrol.BuildConfig
import com.severcontrol.data.*

/** Accepts "host", "host:port" or full URLs; applies the default port for the server type. */
fun normalizeUrl(input: String, type: ServerType): String? {
    var s = input.trim(); if (s.isEmpty()) return null
    if (!s.contains("://")) s = "https://$s"
    val u = runCatching { java.net.URI(s) }.getOrNull() ?: return null
    val host = u.host ?: return null
    val scheme = u.scheme?.lowercase().takeIf { it == "http" || it == "https" } ?: return null
    val port = if (u.port != -1) u.port else when (type) { ServerType.PROXMOX -> 8006; ServerType.TRUENAS -> if (scheme == "https") 443 else 80; ServerType.SYNOLOGY -> if (scheme == "https") 5001 else 5000 }
    val h = if (host.contains(":") && !host.startsWith("[")) "[$host]" else host
    return "$scheme://$h:$port"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServerForm(vm: AppViewModel, existing: ServerConfig?, onClose: () -> Unit, canCancel: Boolean) {
    var type by remember { mutableStateOf(existing?.type ?: ServerType.PROXMOX) }
    var name by remember { mutableStateOf(existing?.name ?: "") }
    val urls = remember { mutableStateListOf<String>().apply { addAll(existing?.urls ?: listOf("")) } }
    var tokenId by remember { mutableStateOf(existing?.tokenId ?: "") }
    var secret by remember { mutableStateOf(existing?.tokenSecret ?: "") }
    var user by remember { mutableStateOf(existing?.username ?: "") }
    var pass by remember { mutableStateOf(existing?.password ?: "") }
    var sshUser by remember { mutableStateOf(existing?.sshUser ?: "root") }
    var sshPass by remember { mutableStateOf(existing?.sshPassword ?: "") }
    var trust by remember { mutableStateOf(existing?.trustSelfSigned ?: true) }
    var menu by remember { mutableStateOf(false) }
    val loading by vm.loading.collectAsState()
    val message by vm.message.collectAsState()
    val clean = urls.mapNotNull { normalizeUrl(it, type) }.distinct()

    Scaffold(topBar = { TopAppBar(title = { Text(if (existing == null) "Add server" else "Edit server") },
        navigationIcon = { if (canCancel) IconButton(onClose) { Icon(Icons.Default.Close, "Close") } }) }) { pad ->
        Column(Modifier.padding(pad).padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            ExposedDropdownMenuBox(menu, { menu = it }) {
                OutlinedTextField(type.label, {}, readOnly = true, label = { Text("Server type") }, modifier = Modifier.menuAnchor().fillMaxWidth(),
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(menu) })
                ExposedDropdownMenu(menu, { menu = false }) { ServerType.entries.forEach { t -> DropdownMenuItem({ Text(t.label) }, { type = t; menu = false }) } }
            }
            OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Text("Addresses (tried in order, first that works is used)", style = MaterialTheme.typography.labelLarge)
            urls.forEachIndexed { i, u ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(u, { urls[i] = it }, label = { Text(if (i == 0) "Primary" else "Backup $i") }, singleLine = true, modifier = Modifier.weight(1f))
                    if (urls.size > 1) IconButton({ urls.removeAt(i) }) { Icon(Icons.Default.Remove, "Remove") }
                }
            }
            TextButton({ urls.add("") }) { Icon(Icons.Default.Add, null); Text("Add backup address") }
            if (type == ServerType.PROXMOX) Text("Other cluster nodes are added automatically when you save.", style = MaterialTheme.typography.labelSmall)

            when (type) {
                ServerType.PROXMOX -> {
                    OutlinedTextField(tokenId, { tokenId = it }, label = { Text("API token ID (user@realm!name)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(secret, { secret = it }, label = { Text("API token secret") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                    Text("…or username and password instead of a token:", style = MaterialTheme.typography.labelSmall)
                    OutlinedTextField(user, { user = it }, label = { Text("Username (user@pam)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(pass, { pass = it }, label = { Text("Password") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                    Text("SSH (needed for the file manager's node and container browsing)", style = MaterialTheme.typography.labelLarge)
                    OutlinedTextField(sshUser, { sshUser = it }, label = { Text("SSH user") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(sshPass, { sshPass = it }, label = { Text("SSH password") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                }
                ServerType.TRUENAS -> OutlinedTextField(secret, { secret = it }, label = { Text("API key") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                ServerType.SYNOLOGY -> {
                    OutlinedTextField(user, { user = it }, label = { Text("DSM username") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(pass, { pass = it }, label = { Text("DSM password") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(trust, { trust = it }); Spacer(Modifier.width(8.dp)); Text("Trust self-signed certificate")
            }
            message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Button(
                onClick = { vm.saveServer(ServerConfig(existing?.id ?: java.util.UUID.randomUUID().toString(), name.ifBlank { clean.firstOrNull() ?: "Server" }, type, clean,
                    tokenId.trim(), secret.trim(), user.trim(), pass, trust, sshUser.trim(), sshPass), onClose) },
                enabled = clean.isNotEmpty() && !loading, modifier = Modifier.fillMaxWidth(),
            ) { if (loading) CircularProgressIndicator(Modifier.size(18.dp)) else Text("Test & save") }
        }
    }
}

@Composable
fun SettingsScreen(vm: AppViewModel, onAdd: () -> Unit, onEdit: (ServerConfig) -> Unit) {
    val servers by vm.servers.collectAsState()
    val release by vm.release.collectAsState()
    val progress by vm.updateProgress.collectAsState()
    val addons by vm.installedAddons.collectAsState()
    val cmds by vm.commands.collectAsState()
    val log by vm.addonLog.collectAsState()
    val hosts by vm.sshHosts.collectAsState()
    var repo by remember { mutableStateOf("") }
    var toDelete by remember { mutableStateOf<ServerConfig?>(null) }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { Text("Servers", style = MaterialTheme.typography.titleMedium) }
        items(servers, key = { it.id }) { s ->
            Card(Modifier.fillMaxWidth()) { Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { Text(s.name); Text("${s.type.label} · ${s.urls.size} address(es)", style = MaterialTheme.typography.labelSmall) }
                IconButton({ onEdit(s) }) { Icon(Icons.Default.Edit, "Edit") }
                IconButton({ toDelete = s }) { Icon(Icons.Default.Delete, "Delete") }
            } }
        }
        item { OutlinedButton(onAdd) { Icon(Icons.Default.Add, null); Text("Add server") } }

        item { HorizontalDivider(Modifier.padding(vertical = 8.dp)); Text("SSH hosts", style = MaterialTheme.typography.titleMedium)
            Text("Host keys are saved the first time you connect. A changed key is refused until you forget it here.", style = MaterialTheme.typography.labelSmall) }
        items(hosts.entries.toList(), key = { it.key }) { h ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { Text(h.key); Text(h.value, style = MaterialTheme.typography.labelSmall) }
                TextButton({ vm.forgetHost(h.key) }) { Text("Forget") }
            }
        }
        item { HorizontalDivider(Modifier.padding(vertical = 8.dp)); Text("Updates", style = MaterialTheme.typography.titleMedium) }
        item {
            Text("Version ${BuildConfig.VERSION_NAME} · ${BuildConfig.UPDATE_REPO}", style = MaterialTheme.typography.labelSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(vm::checkUpdate) { Text("Check for updates") }
                release?.let { Button(vm::installUpdate, enabled = progress == null) { Text("Install ${it.version}") } }
            }
            progress?.let { LinearProgressIndicator(progress = { it }, Modifier.fillMaxWidth().padding(top = 8.dp)) }
            release?.let { Text(it.notes.take(400), style = MaterialTheme.typography.bodySmall) }
        }

        item { HorizontalDivider(Modifier.padding(vertical = 8.dp)); Text("Add-ons", style = MaterialTheme.typography.titleMedium) }
        item {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(repo, { repo = it }, label = { Text("GitHub owner/repo") }, singleLine = true, modifier = Modifier.weight(1f))
                Button({ vm.installAddon(repo) }, enabled = repo.contains('/')) { Text("Install") }
            }
            Text("Add-ons run in a sandbox and only get the permissions their manifest lists. Review the code before enabling.", style = MaterialTheme.typography.labelSmall)
        }
        items(addons, key = { it.id }) { a ->
            Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) { Text("${a.name} ${a.version}"); Text(a.description, style = MaterialTheme.typography.labelSmall) }
                    var on by remember(a.id) { mutableStateOf(vm.addonEnabled(a.id)) }
                    Switch(on, { on = it; vm.setAddon(a.id, it) })
                    IconButton({ vm.removeAddon(a.id) }) { Icon(Icons.Default.Delete, "Remove") }
                }
                if (a.permissions.isNotEmpty()) Text("Permissions: ${a.permissions.joinToString()}" + if (a.hosts.isNotEmpty()) " · hosts: ${a.hosts.joinToString()}" else "", style = MaterialTheme.typography.labelSmall)
                cmds.filter { it.addonId == a.id }.forEach { c -> TextButton({ vm.runCommand(c) }) { Text(c.title) } }
            } }
        }
        if (log.isNotEmpty()) item { Text(log.takeLast(8).joinToString("\n"), style = MaterialTheme.typography.labelSmall) }
    }
    toDelete?.let { s -> AlertDialog({ toDelete = null }, title = { Text("Remove ${s.name}?") }, text = { Text("Saved credentials for it are deleted from this phone.") },
        confirmButton = { TextButton({ vm.deleteServer(s.id); toDelete = null }) { Text("Remove") } }, dismissButton = { TextButton({ toDelete = null }) { Text("Cancel") } }) }
}
