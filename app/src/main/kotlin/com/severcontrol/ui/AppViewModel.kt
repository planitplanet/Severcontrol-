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

    fun select(id: String) { activeId.value = id; store.activeId = id; resources.value = emptyList(); tasks.value = emptyList(); refresh() }

    fun refresh() { val b = be() ?: return; launch {
        resources.value = b.resources()
        tasks.value = runCatching { b.tasks() }.getOrDefault(emptyList())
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
    fun forgetHost(id: String) { knownHosts.remove(id); sshHosts.value = knownHosts.all() }
    val fileSource = MutableStateFlow<FileSource?>(null)
    val filePath = MutableStateFlow("/")
    val entries = MutableStateFlow<List<FileEntry>>(emptyList())
    private var files: FileBackend? = null
    val canWrite get() = files?.canWrite == true

    fun sourcesFor(): List<FileSource> {
        val c = active ?: return emptyList()
        return when (c.type) {
            ServerType.PROXMOX -> buildList {
                val nodes = resources.value.filter { it.kind == "node" }.map { it.name }
                add(FileSource.PveStorage); add(FileSource.NodeShell)
                resources.value.filter { it.kind == "lxc" }.forEach { add(FileSource.Lxc(it.node, it.vmid ?: 0, it.name)) }
            }
            else -> listOf(FileSource.Nas)
        }
    }

    private fun host(c: ServerConfig) = Uri.parse(c.urls.first()).host ?: c.urls.first()

    fun openSource(s: FileSource) {
        val c = active ?: return
        val b = be()
        files = when (s) {
            FileSource.PveStorage -> PveStorageFiles(b as PveBackend, resources.value.firstOrNull { it.kind == "node" }?.name ?: "")
            FileSource.NodeShell -> SftpFiles(SshConnection(host(c), c.sshUser, c.sshPassword, tofu))
            is FileSource.Lxc -> LxcFiles(SshConnection(host(c), c.sshUser, c.sshPassword, tofu), s.vmid)
            is FileSource.GuestSftp -> SftpFiles(SshConnection(s.host, c.sshUser, c.sshPassword, tofu))
            FileSource.Nas -> when (b) {
                is TrueNasBackend -> NasFiles { b.listDir(it.ifEmpty { "/mnt" }) }
                is SynologyBackend -> NasFiles { b.listDir(it) }
                else -> null
            }
        }
        fileSource.value = s
        cd(if (s == FileSource.NodeShell || s is FileSource.Lxc) "/" else "/")
    }

    fun cd(path: String) { val f = files ?: return; launch {
        entries.value = f.list(path); filePath.value = path
    } }
    fun up() { val p = filePath.value; if (p != "/") cd(p.trimEnd('/').substringBeforeLast('/').ifEmpty { "/" }) }
    fun deleteFile(e: FileEntry) { val f = files ?: return; launch { f.delete(e.path); entries.value = f.list(filePath.value) } }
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

    // ---- console ----
    val term = MutableStateFlow<TerminalSession?>(null)
    val vnc = MutableStateFlow<VncSession?>(null)
    fun closeConsole() { term.value?.close(); vnc.value?.close(); term.value = null; vnc.value = null }
    fun openTerminal(kind: String, node: String, vmid: Int?) { val p = be() as? PveBackend ?: return; closeConsole()
        val t = TerminalSession(p, kind, node, vmid); term.value = t
        viewModelScope.launch { try { t.connect() } catch (e: Exception) { t.error.value = e.message; t.status.value = ConsoleStatus.ERROR } } }
    fun openVnc(node: String, vmid: Int) { val p = be() as? PveBackend ?: return; closeConsole()
        val v = VncSession(p, node, vmid); vnc.value = v
        viewModelScope.launch { try { v.connect() } catch (e: Exception) { v.error.value = e.message; v.status.value = ConsoleStatus.ERROR } } }
    override fun onCleared() { closeConsole() }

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
        try { val f = Updater.download(getApplication(), r) { updateProgress.value = it }; Updater.install(getApplication(), f) }
        finally { updateProgress.value = null }
    } }

    // ---- add-ons ----
    private val addons = AddonManager(app) { JSONArray(servers.value.map { it.toJson() }).toString() }
    val installedAddons = MutableStateFlow(addons.installed())
    val commands = MutableStateFlow<List<AddonCommand>>(emptyList())
    val addonLog = MutableStateFlow<List<String>>(emptyList())
    private fun log(s: String) { addonLog.value = (addonLog.value + s).takeLast(100) }
    fun addonEnabled(id: String) = addons.enabled(id)
    fun reloadAddons() { installedAddons.value = addons.installed(); commands.value = addons.commands(::log) }
    fun installAddon(repo: String) = launch { val m = addons.installFromGithub(repo.trim()); message.value = "Installed ${m.name} (disabled until you enable it)"; reloadAddons() }
    fun setAddon(id: String, on: Boolean) { addons.setEnabled(id, on); reloadAddons() }
    fun removeAddon(id: String) { addons.uninstall(id); reloadAddons() }
    fun runCommand(c: AddonCommand) = launch { message.value = addons.run(c, ::log) }

    init { if (active != null) refresh(); reloadAddons() }
}
