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

    private suspend fun call(method: String, path: String, form: Map<String, String>? = null): Any? =
        failover.run { base ->
            if (!hasToken && ticket == null) login(base)
            val b = Request.Builder().url("$base/api2/json/$path").auth()
            when (method) {
                "GET" -> b.get()
                "POST" -> b.post(FormBody.Builder().apply { form?.forEach { (k, v) -> add(k, v) } }.build())
                "DELETE" -> b.delete()
            }
            val txt = try { Http.exec(client, b.build()) } catch (e: com.severcontrol.net.ApiException) {
                if (e.code == 401 && !hasToken) { ticket = null }   // expired ticket: re-login on next try
                throw e
            }
            JSONObject(txt).opt("data")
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

    /** Storage contents (ISOs, backups, templates) for the file manager. */
    suspend fun storageContent(node: String, storage: String): List<JSONObject> {
        val a = call("GET", "nodes/$node/storage/$storage/content") as JSONArray
        return (0 until a.length()).map { a.getJSONObject(it) }
    }

    suspend fun deleteVolume(node: String, storage: String, volid: String) {
        call("DELETE", "nodes/$node/storage/$storage/content/${java.net.URLEncoder.encode(volid, "UTF-8")}")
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
