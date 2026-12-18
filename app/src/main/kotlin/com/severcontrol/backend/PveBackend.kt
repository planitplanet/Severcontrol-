package com.severcontrol.backend

import com.severcontrol.data.*
import com.severcontrol.net.Http
import okhttp3.FormBody
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

class PveBackend(config: ServerConfig) : BaseBackend(config), ServerBackend {
    private var ticket: String? = null
    private var csrf: String? = null

    val usesToken get() = hasToken
    private val hasToken get() = config.tokenId.isNotBlank() && config.tokenSecret.isNotBlank()

    private suspend fun login(base: String) {
        val body = FormBody.Builder().add("username", config.username).add("password", config.password).build()
        val r = JSONObject(Http.exec(client, Request.Builder().url("$base/api2/json/access/ticket").post(body).build()))
        val d = r.getJSONObject("data")
        ticket = d.getString("ticket"); csrf = d.getString("CSRFPreventionToken")
    }

    private fun Request.Builder.auth(): Request.Builder = apply {
        if (hasToken) header("Authorization", "PVEAPIToken=${config.tokenId}=${config.tokenSecret}")
        else ticket?.let { header("Cookie", "PVEAuthCookie=$it"); csrf?.let { c -> header("CSRFPreventionToken", c) } }
    }

    private suspend fun call(method: String, path: String, form: Map<String, String>? = null): Any? {
        suspend fun once(): Any? = failover.run { base ->
            if (!hasToken && ticket == null) login(base)
            val b = Request.Builder().url("$base/api2/json/$path").auth()
            when (method) {
                "GET" -> b.get()
                "POST" -> b.post(FormBody.Builder().apply { form?.forEach { (k, v) -> add(k, v) } }.build())
                "DELETE" -> b.delete()
            }
            JSONObject(Http.exec(client, b.build())).opt("data")
        }
        return try { once() } catch (e: com.severcontrol.net.ApiException) {
            // Tickets expire after ~2 h: log in again once and retry.
            if (e.code == 401 && !hasToken) { ticket = null; once() } else throw e
        }
    }

    override suspend fun test(): String =
        (call("GET", "version") as JSONObject).let { "Proxmox VE ${it.optString("version")}" }

    override suspend fun resources(): List<Resource> {
        val a = call("GET", "cluster/resources") as JSONArray
        return (0 until a.length()).map { a.getJSONObject(it) }.mapNotNull { o ->
            val type = o.optString("type")
            if (type !in listOf("qemu", "lxc", "node", "storage")) return@mapNotNull null
            Resource(
                id = o.optString("id"), kind = type,
                name = o.optString("name", o.optString("storage", o.optString("node"))),
                node = o.optString("node"),
                vmid = if (o.has("vmid")) o.optInt("vmid") else null,
                status = o.optString("status"),
                cpu = o.optDouble("cpu", 0.0), mem = o.optLong("mem"), maxMem = o.optLong("maxmem"),
                disk = o.optLong("disk"), maxDisk = o.optLong("maxdisk"), uptime = o.optLong("uptime"),
            )
        }
    }

    override suspend fun action(r: Resource, action: String) {
        require(r.isGuest && r.vmid != null) { "Not a guest" }
        call("POST", "nodes/${r.node}/${r.kind}/${r.vmid}/status/$action")
    }

    override suspend fun tasks(): List<TaskInfo> {
        val a = call("GET", "cluster/tasks") as JSONArray
        return (0 until a.length()).map { a.getJSONObject(it) }.map {
            TaskInfo(it.optString("upid"), it.optString("node"), it.optString("type"), it.optString("user"),
                it.optLong("starttime"), it.optString("status", if (it.optInt("endtime") == 0) "running" else ""))
        }
    }

    /** Reads the IPs of every cluster node so the rest of the cluster can be used as failover addresses. */
    override suspend fun discoverAddresses(): List<String> {
        val a = call("GET", "cluster/status") as JSONArray
        return (0 until a.length()).map { a.getJSONObject(it) }
            .filter { it.optString("type") == "node" && it.optString("ip").isNotBlank() }
            .map { "https://${it.getString("ip")}:8006" }
    }

    /** node name -> IP, so SSH goes to the node the user picked rather than whichever address answered first. */
    suspend fun nodeIps(): Map<String, String> {
        val a = call("GET", "cluster/status") as JSONArray
        return (0 until a.length()).map { a.getJSONObject(it) }.filter { it.optString("type") == "node" && it.optString("ip").isNotBlank() }
            .associate { it.getString("name") to it.getString("ip") }
    }

    /** Storage contents (ISOs, backups, templates) for the file manager. */
    suspend fun storageContent(node: String, storage: String): List<JSONObject> {
        val a = call("GET", "nodes/$node/storage/$storage/content") as JSONArray
        return (0 until a.length()).map { a.getJSONObject(it) }
    }

    suspend fun deleteVolume(node: String, storage: String, volid: String) {
        call("DELETE", "nodes/$node/storage/$storage/content/${java.net.URLEncoder.encode(volid, "UTF-8").replace("%3A", ":").replace("%2F", "/")}")
    }

    // ---- guest detail ----
    private fun gp(r: Resource) = "nodes/${r.node}/${r.kind}/${r.vmid}"
    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")

    suspend fun guestConfig(r: Resource) = PveParsers.config(call("GET", "${gp(r)}/config") as JSONObject)
    suspend fun rrd(r: Resource, timeframe: String) = PveParsers.rrd(call("GET", "${gp(r)}/rrddata?timeframe=${enc(timeframe)}&cf=AVERAGE") as JSONArray)
    suspend fun snapshots(r: Resource) = PveParsers.snapshots(call("GET", "${gp(r)}/snapshot") as JSONArray)

    suspend fun createSnapshot(r: Resource, name: String, description: String, withRam: Boolean): String {
        require(Regex("[A-Za-z][A-Za-z0-9_-]{0,39}").matches(name)) { "Snapshot name: start with a letter, then letters, digits, - or _" }
        val f = mutableMapOf("snapname" to name)
        if (description.isNotBlank()) f["description"] = description
        if (withRam && r.kind == "qemu") f["vmstate"] = "1"
        return call("POST", "${gp(r)}/snapshot", f) as String
    }
    suspend fun deleteSnapshot(r: Resource, name: String) = call("DELETE", "${gp(r)}/snapshot/${enc(name)}") as? String
    suspend fun rollback(r: Resource, name: String) = call("POST", "${gp(r)}/snapshot/${enc(name)}/rollback") as? String

    suspend fun nextId(): Int = (call("GET", "cluster/nextid")).toString().toInt()

    suspend fun clone(r: Resource, newId: Int, name: String, full: Boolean, targetNode: String?): String {
        val f = mutableMapOf("newid" to newId.toString(), "full" to if (full) "1" else "0")
        if (name.isNotBlank()) f[if (r.kind == "lxc") "hostname" else "name"] = name
        if (!targetNode.isNullOrBlank() && targetNode != r.node) f["target"] = targetNode
        return call("POST", "${gp(r)}/clone", f) as String
    }

    /** Running VMs migrate live (online=1); running containers restart on the target. */
    suspend fun migrate(r: Resource, target: String): String {
        require(target.isNotBlank() && target != r.node) { "Pick a different node" }
        val f = mutableMapOf("target" to target)
        if (r.running) f[if (r.kind == "qemu") "online" else "restart"] = "1"
        return call("POST", "${gp(r)}/migrate", f) as String
    }

    /** Backup-capable storages on the guest's node. */
    suspend fun backupStorages(node: String): List<String> {
        val a = call("GET", "nodes/$node/storage?content=backup") as JSONArray
        return (0 until a.length()).map { a.getJSONObject(it).getString("storage") }
    }
    suspend fun backups(r: Resource): List<Backup> = backupStorages(r.node).flatMap { st ->
        runCatching { PveParsers.backups(call("GET", "nodes/${r.node}/storage/$st/content?content=backup&vmid=${r.vmid}") as JSONArray, st) }.getOrDefault(emptyList())
    }.sortedByDescending { it.time }
    suspend fun backupNow(r: Resource, storage: String, mode: String): String =
        call("POST", "nodes/${r.node}/vzdump", mapOf("vmid" to r.vmid.toString(), "storage" to storage, "mode" to mode, "compress" to "zstd")) as String
    suspend fun deleteBackup(node: String, b: Backup) = deleteVolume(node, b.storage, b.volid)

    suspend fun nodeNames(): List<String> = resources().filter { it.kind == "node" }.map { it.name }

    // ---- tasks, logs, services ----
    suspend fun taskLog(node: String, upid: String, start: Int = 0): List<String> =
        PveParsers.logLines(call("GET", "nodes/$node/tasks/$upid/log?start=$start&limit=1000") as JSONArray)
    /** Returns (status, exitstatus): status is "running" or "stopped"; exitstatus is "OK" or an error text once finished. */
    suspend fun taskStatus(node: String, upid: String): Pair<String, String> =
        (call("GET", "nodes/$node/tasks/$upid/status") as JSONObject).let { it.optString("status") to it.optString("exitstatus") }
    suspend fun stopTask(node: String, upid: String) { call("DELETE", "nodes/$node/tasks/$upid") }
    suspend fun syslog(node: String, limit: Int = 300): List<String> = PveParsers.logLines(call("GET", "nodes/$node/syslog?limit=$limit") as JSONArray)
    suspend fun services(node: String) = PveParsers.services(call("GET", "nodes/$node/services") as JSONArray)
    suspend fun serviceAction(node: String, service: String, action: String) {
        require(action in listOf("start", "stop", "restart", "reload")) { "Bad action" }
        require(Regex("[A-Za-z0-9@._-]+").matches(service)) { "Bad service name" }
        call("POST", "nodes/$node/services/$service/$action")
    }

    /**
     * Restores a vzdump backup. [force] overwrites an existing guest with the same ID (its disks are replaced),
     * so callers must have confirmed with the user first.
     */
    suspend fun restoreBackup(node: String, volid: String, vmid: Int, force: Boolean, storage: String?): String {
        val kind = PveParsers.backupKind(volid) ?: throw IllegalArgumentException("Not a guest backup: $volid")
        val f = mutableMapOf("vmid" to vmid.toString())
        if (kind == "qemu") f["archive"] = volid else { f["ostemplate"] = volid; f["restore"] = "1" }
        if (force) f["force"] = "1"
        if (!storage.isNullOrBlank()) f["storage"] = storage
        return call("POST", "nodes/$node/$kind", f) as String
    }

    // ---- consoles ----
    data class ProxyInfo(val port: Int, val ticket: String, val user: String, val password: String)

    /** Opens a terminal (`node`, `lxc`, or serial `qemu`) or VNC (`vnc`) websocket. Returns the socket and the proxy info. */
    suspend fun openConsole(kind: String, node: String, vmid: Int?, listener: okhttp3.WebSocketListener): Pair<okhttp3.WebSocket, ProxyInfo> {
        val vnc = kind == "vnc"
        val base = when (kind) { "node" -> "nodes/$node"; "lxc" -> "nodes/$node/lxc/$vmid"; else -> "nodes/$node/qemu/$vmid" }
        val d = if (vnc) call("POST", "$base/vncproxy", mapOf("websocket" to "1", "generate-password" to "1")) as JSONObject
                else call("POST", "$base/termproxy") as JSONObject
        val info = ProxyInfo(d.getString("port").toInt(), d.getString("ticket"), d.optString("user"), d.optString("password", d.getString("ticket")))
        val ws = failover.run { b ->
            val wsUrl = b.replaceFirst("http", "ws") + "/api2/json/$base/vncwebsocket?port=${info.port}&vncticket=" +
                java.net.URLEncoder.encode(info.ticket, "UTF-8")
            client.newWebSocket(Request.Builder().url(wsUrl).auth().header("Sec-WebSocket-Protocol", "binary").build(), listener)
        }
        return ws to info
    }
}
