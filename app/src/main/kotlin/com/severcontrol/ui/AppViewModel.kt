package com.severcontrol.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.severcontrol.BuildConfig
import com.severcontrol.addons.*
import com.severcontrol.console.*
import com.severcontrol.backend.*
import com.severcontrol.data.*
import com.severcontrol.files.*
import com.severcontrol.update.*
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import org.json.JSONArray

class AppViewModel(app: Application) : AndroidViewModel(app) {
    private val store = ServerStore(app)
    val servers = MutableStateFlow(store.load())
    val activeId = MutableStateFlow(store.activeId ?: servers.value.firstOrNull()?.id)
    val active: ServerConfig? get() = servers.value.firstOrNull { it.id == activeId.value }

    val resources = MutableStateFlow<List<Resource>>(emptyList())
    val tasks = MutableStateFlow<List<TaskInfo>>(emptyList())
    val loading = MutableStateFlow(false)
    val message = MutableStateFlow<String?>(null)
    val address = MutableStateFlow<String?>(null)
    /** Set when the last refresh failed, so the UI can show a persistent banner instead of a vanishing toast. */
    val offline = MutableStateFlow<String?>(null)

    private var backend: ServerBackend? = null
    private var backendFor: ServerConfig? = null
    private fun be(): ServerBackend? = active?.let { c ->
        if (backendFor != c) { backend = c.backend(); backendFor = c }
        backend
    }

    fun toast(m: String?) { message.value = m }
    private fun launch(block: suspend () -> Unit) = viewModelScope.launch {
        loading.value = true
        try { block() } catch (e: Exception) { message.value = e.message ?: e.javaClass.simpleName } finally { loading.value = false }
    }
    private fun markOfflineOnFail(block: suspend () -> Unit) = launch { try { block() } catch (e: Exception) { offline.value = e.message ?: "Can't reach the server"; throw e } }

    fun select(id: String) { activeId.value = id; store.activeId = id; resources.value = emptyList(); tasks.value = emptyList(); refresh() }

    fun refresh() { val b = be() ?: return; markOfflineOnFail {
        resources.value = b.resources()
        tasks.value = runCatching { b.tasks() }.getOrDefault(emptyList())
        address.value = b.currentAddress; offline.value = null
    } }

    /** Background refresh: no spinner, no error toasts (the next manual refresh reports problems). */
    fun refreshQuiet() { val b = be() ?: return; viewModelScope.launch {
        runCatching { resources.value = b.resources(); tasks.value = runCatching { b.tasks() }.getOrDefault(tasks.value); address.value = b.currentAddress; offline.value = null }
            .onFailure { offline.value = it.message ?: "Can't reach the server" }
    } }

    fun guestAction(r: Resource, action: String) { val b = be() ?: return; launch {
        b.action(r, action); message.value = "$action sent to ${r.name}"; resources.value = b.resources()
    } }

    /** Tests the connection, then for Proxmox adds every other cluster node's IP as a failover address. */
    fun saveServer(cfg: ServerConfig, onDone: () -> Unit) = launch {
        val b = cfg.backend()
        val info = b.test()
        val extra = runCatching { b.discoverAddresses() }.getOrDefault(emptyList())
        val merged = (cfg.urls + extra.filter { it !in cfg.urls }).distinct()
        val final = cfg.copy(urls = merged)
        servers.value = servers.value.filter { it.id != cfg.id } + final
        store.save(servers.value)
        if (activeId.value == null || activeId.value == cfg.id) select(final.id)
        message.value = "$info. ${merged.size} address(es) saved."
        onDone()
    }

    fun deleteServer(id: String) {
        servers.value = servers.value.filter { it.id != id }; store.save(servers.value)
        if (activeId.value == id) { activeId.value = servers.value.firstOrNull()?.id; store.activeId = activeId.value; refresh() }
    }

    // ---- files ----
    val knownHosts = PrefsKnownHosts(app)
    private val tofu = TofuVerifier(knownHosts)
    val sshHosts = MutableStateFlow(knownHosts.all())
    val certPins = MutableStateFlow(com.severcontrol.net.Pins.store?.all() ?: emptyMap())
    fun forgetPin(id: String) { com.severcontrol.net.Pins.store?.remove(id); certPins.value = com.severcontrol.net.Pins.store?.all() ?: emptyMap() }
    fun forgetHost(id: String) { knownHosts.remove(id); sshHosts.value = knownHosts.all() }
    val fileSource = MutableStateFlow<FileSource?>(null)
    val filePath = MutableStateFlow("/")
    val entries = MutableStateFlow<List<FileEntry>>(emptyList())
    private var files: FileBackend? = null
    val caps get() = files?.caps ?: FileCaps.NONE

    fun sourcesFor(): List<FileSource> {
        val c = active ?: return emptyList()
        return when (c.type) {
            ServerType.PROXMOX -> buildList {
                nodes.forEach { add(FileSource.PveStorage(it)); add(FileSource.NodeShell(it)) }
                resources.value.filter { it.kind == "lxc" }.forEach { add(FileSource.Lxc(it.node, it.vmid ?: 0, it.name)) }
            }
            else -> listOf(FileSource.Nas)
        }
    }

    private fun host(c: ServerConfig) = Uri.parse(c.urls.first()).host ?: c.urls.first()

    fun openSource(s: FileSource) { val c = active ?: return; val b = be(); launch {
        val ips = (b as? PveBackend)?.let { runCatching { it.nodeIps() }.getOrDefault(emptyMap()) } ?: emptyMap()
        fun hostFor(node: String) = ips[node] ?: host(c)
        files = when (s) {
            is FileSource.PveStorage -> PveStorageFiles(b as PveBackend, s.node)
            is FileSource.NodeShell -> SftpFiles(SshConnection(hostFor(s.node), c.sshUser, c.sshPassword, tofu))
            is FileSource.Lxc -> LxcFiles(SshConnection(hostFor(s.node), c.sshUser, c.sshPassword, tofu), s.vmid)
            is FileSource.GuestSftp -> SftpFiles(SshConnection(s.host, c.sshUser, c.sshPassword, tofu))
            FileSource.Nas -> when (b) {
                is NasOps -> NasFiles(b)
                else -> null
            }
        }
        fileSource.value = s
        sshHosts.value = knownHosts.all()
        val start = if (s is FileSource.Nas && b is TrueNasBackend) "/mnt" else "/"
        entries.value = files!!.list(start); filePath.value = start
        sshHosts.value = knownHosts.all()
    } }

    fun cd(path: String) { val f = files ?: return; launch {
        entries.value = f.list(path); filePath.value = path
    } }
    fun up() { val p = filePath.value; if (p != "/") cd(parentPath(p)) }
    fun refreshFiles() = cd(filePath.value)
    fun deleteFile(e: FileEntry) { val f = files ?: return; launch { f.delete(e.path); entries.value = f.list(filePath.value) } }
    fun rename(e: FileEntry, newName: String) { val f = files ?: return; launch { f.rename(e.path, newName); entries.value = f.list(filePath.value) } }

    // text viewer/editor for small files
    val textFile = MutableStateFlow<Pair<FileEntry, String>?>(null)
    fun openText(e: FileEntry) { val f = files ?: return; launch {
        require(e.size <= 256 * 1024) { "Too large to edit here (max 256 KB). Download it instead." }
        val bos = java.io.ByteArrayOutputStream(); f.download(e.path, bos)
        val bytes = bos.toByteArray(); require(bytes.none { it.toInt() == 0 }) { "Binary file; download it instead." }
        textFile.value = e to String(bytes, Charsets.UTF_8)
    } }
    fun saveText(e: FileEntry, text: String) { val f = files ?: return; launch {
        f.upload(filePath.value, e.name, java.io.ByteArrayInputStream(text.toByteArray(Charsets.UTF_8))); textFile.value = null; entries.value = f.list(filePath.value); message.value = "Saved ${e.name}"
    } }
    fun closeText() { textFile.value = null }

    fun mkdir(name: String) { val f = files ?: return; launch { f.mkdir(join(filePath.value, name)); entries.value = f.list(filePath.value) } }
    fun download(e: FileEntry, uri: Uri) { val f = files ?: return; launch {
        getApplication<Application>().contentResolver.openOutputStream(uri)!!.use { f.download(e.path, it) }; message.value = "Saved ${e.name}"
    } }
    fun upload(uri: Uri, name: String) { val f = files ?: return; launch {
        getApplication<Application>().contentResolver.openInputStream(uri)!!.use { f.upload(filePath.value, name, it) }
        entries.value = f.list(filePath.value); message.value = "Uploaded $name"
    } }

    // ---- guest detail ----
    val detail = MutableStateFlow<Resource?>(null)
    val snapshots = MutableStateFlow<List<Snapshot>>(emptyList())
    val backups = MutableStateFlow<List<Backup>>(emptyList())
    val backupStorages = MutableStateFlow<List<String>>(emptyList())
    val rrd = MutableStateFlow<List<RrdPoint>>(emptyList())
    val guestConfig = MutableStateFlow<List<Pair<String, String>>>(emptyList())
    val timeframe = MutableStateFlow("hour")
    val nodes get() = resources.value.filter { it.kind == "node" }.map { it.name }
    private val pve get() = be() as? PveBackend

    fun openGuest(r: Resource?) { detail.value = r; snapshots.value = emptyList(); backups.value = emptyList(); rrd.value = emptyList(); guestConfig.value = emptyList()
        if (r != null) loadDetail() }
    /** Re-reads the guest so the header reflects power state after an action. */
    private suspend fun reloadGuest(b: PveBackend) {
        resources.value = b.resources()
        detail.value?.let { d -> detail.value = resources.value.firstOrNull { it.id == d.id } ?: d }
    }
    fun loadDetail() { val b = pve ?: return; val r = detail.value ?: return; launch {
        rrd.value = runCatching { b.rrd(r, timeframe.value) }.getOrDefault(emptyList())
        snapshots.value = runCatching { b.snapshots(r) }.getOrDefault(emptyList())
        guestConfig.value = runCatching { b.guestConfig(r) }.getOrDefault(emptyList())
        backupStorages.value = runCatching { b.backupStorages(r.node) }.getOrDefault(emptyList())
        backups.value = runCatching { b.backups(r) }.getOrDefault(emptyList())
    } }
    fun setTimeframe(t: String) { timeframe.value = t; val b = pve ?: return; val r = detail.value ?: return; launch { rrd.value = b.rrd(r, t) } }
    private fun task(label: String, block: suspend (PveBackend, Resource) -> Any?) { val b = pve ?: return; val r = detail.value ?: return
        launch { block(b, r); message.value = "$label started"; kotlinx.coroutines.delay(1500); reloadGuest(b); loadDetail() } }
    fun snapshot(name: String, desc: String, ram: Boolean) = task("Snapshot") { b, r -> b.createSnapshot(r, name, desc, ram) }
    fun deleteSnapshot(n: String) = task("Delete snapshot") { b, r -> b.deleteSnapshot(r, n) }
    fun rollback(n: String) = task("Rollback") { b, r -> b.rollback(r, n) }
    fun migrate(target: String) = task("Migration") { b, r -> b.migrate(r, target) }
    fun backupNow(storage: String, mode: String) = task("Backup") { b, r -> b.backupNow(r, storage, mode) }
    fun deleteBackup(bk: Backup) = task("Delete backup") { b, r -> b.deleteBackup(r.node, bk) }
    fun clone(name: String, full: Boolean, target: String?) { val b = pve ?: return; val r = detail.value ?: return
        launch { val id = b.nextId(); b.clone(r, id, name, full, target); message.value = "Clone to ID $id started"; kotlinx.coroutines.delay(1500); resources.value = b.resources() } }

    // ---- task log ----
    val openTask = MutableStateFlow<TaskInfo?>(null)
    val taskLines = MutableStateFlow<List<String>>(emptyList())
    val taskState = MutableStateFlow("")
    private var taskJob: kotlinx.coroutines.Job? = null
    fun showTask(t: TaskInfo?) {
        taskJob?.cancel(); openTask.value = t; taskLines.value = emptyList(); taskState.value = ""
        val b = pve ?: return; if (t == null) return
        taskJob = viewModelScope.launch {
            while (true) {
                try {
                    val (st, exit) = b.taskStatus(t.node, t.id)
                    taskLines.value = b.taskLog(t.node, t.id)
                    taskState.value = if (st == "running") "running" else exit.ifBlank { "finished" }
                    if (st != "running") break
                } catch (e: Exception) { taskState.value = "error: ${e.message}"; break }
                kotlinx.coroutines.delay(2000)
            }
        }
    }
    fun stopTask(t: TaskInfo) { val b = pve ?: return; launch { b.stopTask(t.node, t.id); message.value = "Stop requested" } }

    // ---- node detail: syslog + services ----
    val nodeDetail = MutableStateFlow<String?>(null)
    val syslog = MutableStateFlow<List<String>>(emptyList())
    val services = MutableStateFlow<List<ServiceInfo>>(emptyList())
    fun openNode(n: String?) { nodeDetail.value = n; syslog.value = emptyList(); services.value = emptyList(); if (n != null) loadNode() }
    fun loadNode() { val b = pve ?: return; val n = nodeDetail.value ?: return; launch {
        services.value = runCatching { b.services(n) }.getOrDefault(emptyList()); syslog.value = b.syslog(n) } }
    fun serviceAction(svc: String, action: String) { val b = pve ?: return; val n = nodeDetail.value ?: return
        launch { b.serviceAction(n, svc, action); message.value = "$action $svc"; kotlinx.coroutines.delay(1000); services.value = b.services(n) } }
    fun restore(bk: Backup, asNew: Boolean, storage: String?) { val b = pve ?: return; val r = detail.value ?: return; launch {
        val id = if (asNew) b.nextId() else (r.vmid ?: error("No guest"))
        if (!asNew) require(!r.running) { "Stop ${r.name} before restoring over it" }
        b.restoreBackup(r.node, bk.volid, id, force = !asNew, storage = storage)
        message.value = "Restore to ID $id started"; kotlinx.coroutines.delay(1500); resources.value = b.resources()
    } }

    // ---- console (sessions live in ConsoleManager so they survive leaving the app) ----
    val term = ConsoleManager.term
    val vnc = ConsoleManager.vnc
    private fun consoleHint(p: PveBackend, e: Exception) =
        (e.message ?: e.javaClass.simpleName) + if (p.usesToken) "\nSome Proxmox versions refuse consoles for API tokens. If this keeps failing, edit the server and use username + password." else ""
    fun closeConsole() = ConsoleManager.closeAll()
    fun reconnectConsole() { term.value?.let { openTerminal(it.kind, it.node, it.vmid) } ?: vnc.value?.let { openVnc(it.node, it.vmid) } }
    fun openTerminal(kind: String, node: String, vmid: Int?) { val p = be() as? PveBackend ?: return; closeConsole()
        val t = TerminalSession(p, kind, node, vmid); ConsoleManager.term.value = t
        ConsoleManager.title.value = "${active?.name}: " + if (vmid != null) "$kind $vmid" else node
        ConsoleService.start(getApplication())
        ConsoleManager.scope.launch { try { t.connect() } catch (e: Exception) { t.error.value = consoleHint(p, e); t.status.value = ConsoleStatus.ERROR } } }
    fun openVnc(node: String, vmid: Int) { val p = be() as? PveBackend ?: return; closeConsole()
        val v = VncSession(p, node, vmid); ConsoleManager.vnc.value = v
        ConsoleManager.title.value = "${active?.name}: VM $vmid screen"
        ConsoleService.start(getApplication())
        ConsoleManager.scope.launch { try { v.connect() } catch (e: Exception) { v.error.value = consoleHint(p, e); v.status.value = ConsoleStatus.ERROR } } }

    // ---- quick commands ----
    private val quickStore = QuickCommandStore(app)
    val quick = MutableStateFlow(quickStore.load())
    fun addQuick(name: String, cmd: String) { if (name.isBlank() || cmd.isBlank()) return; quick.value = quick.value + QuickCommand(name.trim(), cmd); quickStore.save(quick.value) }
    fun deleteQuick(q: QuickCommand) { quick.value = quick.value - q; quickStore.save(quick.value) }

    // ---- updater ----
    val release = MutableStateFlow<Release?>(null)
    val updateProgress = MutableStateFlow<Float?>(null)
    fun checkUpdate() = launch {
        val r = Updater.latest(BuildConfig.UPDATE_REPO)
        if (r != null && Updater.isNewer(r.version, BuildConfig.VERSION_NAME)) { release.value = r; message.value = "Update ${r.version} available" }
        else { release.value = null; message.value = "You're up to date (${BuildConfig.VERSION_NAME})" }
    }
    fun installUpdate() { val r = release.value ?: return; launch {
        updateProgress.value = 0f
        try { val f = Updater.download(getApplication(), r) { updateProgress.value = it }
            if (!Updater.install(getApplication(), f)) message.value = "Allow installs from Severcontrol in the settings screen that just opened, then tap Install again." }
        finally { updateProgress.value = null }
    } }

    // ---- add-ons ----
    private val addons = AddonManager(app,
        { JSONArray(servers.value.map { it.toJson() }).toString() },
        { JSONArray(resources.value.map { r -> org.json.JSONObject().put("id", r.id).put("kind", r.kind).put("name", r.name).put("node", r.node).put("status", r.status).put("cpu", r.cpu).put("mem", r.mem).put("maxMem", r.maxMem) }).toString() })
    val installedAddons = MutableStateFlow(addons.installed())
    val commands = MutableStateFlow<List<AddonCommand>>(emptyList())
    val addonLog = MutableStateFlow<List<String>>(emptyList())
    private fun log(s: String) { addonLog.value = (addonLog.value + s).takeLast(100) }
    fun addonEnabled(id: String) = addons.enabled(id)
    val addonResult = MutableStateFlow<Pair<String, String>?>(null)
    fun reloadAddons() { viewModelScope.launch(kotlinx.coroutines.Dispatchers.Default) { installedAddons.value = addons.installed(); commands.value = addons.commands(::log) } }
    fun dismissAddonResult() { addonResult.value = null }
    fun installAddon(repo: String) = launch { val m = addons.installFromGithub(repo.trim()); message.value = "Installed ${m.name} (disabled until you enable it)"; reloadAddons() }
    fun setAddon(id: String, on: Boolean) { addons.setEnabled(id, on); reloadAddons() }
    fun removeAddon(id: String) { addons.uninstall(id); reloadAddons() }
    /** QuickJS in this version can't be interrupted, so a runaway add-on is abandoned after 10 s (its thread keeps running until the app restarts). */
    fun runCommand(c: AddonCommand) = launch {
        val job = viewModelScope.async(kotlinx.coroutines.Dispatchers.Default) { try { addons.run(c, ::log) } catch (e: Exception) { log("[${c.addonId}] ${e.message}"); "Error: ${e.message}" } }
        val out = kotlinx.coroutines.withTimeoutOrNull(10_000) { job.await() } ?: "Timed out after 10 s. Disable the add-on."
        addonResult.value = c.title to out
    }

    init { if (active != null) refresh(); reloadAddons() }
}
