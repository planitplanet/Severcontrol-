package com.severcontrol.backend

import com.severcontrol.data.*
import com.severcontrol.net.Http
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

/** TrueNAS REST API v2.0 with an API key (Credentials > API Keys). */
class TrueNasBackend(config: ServerConfig) : BaseBackend(config), ServerBackend {
    private suspend fun call(method: String, path: String, body: JSONObject? = null): String =
        failover.run { base ->
            val b = Request.Builder().url("$base/api/v2.0/$path")
                .header("Authorization", "Bearer ${config.tokenSecret}")
            when (method) {
                "GET" -> b.get()
                else -> b.post(Http.jsonBody(body ?: JSONObject()))
            }
            Http.exec(client, b.build())
        }

    override suspend fun test(): String {
        val o = JSONObject(call("GET", "system/info"))
        return "TrueNAS ${o.optString("version")} (${o.optString("hostname")})"
    }

    override suspend fun resources(): List<Resource> {
        val host = JSONObject(call("GET", "system/info")).optString("hostname")
        val out = mutableListOf<Resource>()
        val pools = JSONArray(call("GET", "pool"))
        for (i in 0 until pools.length()) pools.getJSONObject(i).let {
            out += Resource("pool/${it.optString("name")}", "pool", it.optString("name"), host,
                status = it.optString("status"), disk = it.optLong("allocated"), maxDisk = it.optLong("size"))
        }
        val svc = JSONArray(call("GET", "service"))
        for (i in 0 until svc.length()) svc.getJSONObject(i).let {
            out += Resource("service/${it.optString("service")}", "service", it.optString("service"), host,
                status = if (it.optString("state") == "RUNNING") "running" else "stopped")
        }
        return out
    }

    override suspend fun action(r: Resource, action: String) {
        require(r.kind == "service") { "Only services can be controlled" }
        call("POST", "service/$action", JSONObject().put("service", r.name))
    }

    suspend fun listDir(path: String): List<FileEntry> {
        val a = JSONArray(call("POST", "filesystem/listdir", JSONObject().put("path", path)))
        return (0 until a.length()).map { a.getJSONObject(it) }.map {
            FileEntry(it.optString("name"), it.optString("path"), it.optString("type") == "DIRECTORY", it.optLong("size"))
        }
    }
}
