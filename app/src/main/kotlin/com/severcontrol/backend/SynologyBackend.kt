package com.severcontrol.backend

import com.severcontrol.data.*
import com.severcontrol.net.Http
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.json.JSONObject

/** Synology DSM Web API (FileStation + DSM info). Log in with a DSM account. */
class SynologyBackend(config: ServerConfig) : BaseBackend(config), ServerBackend {
    private var sid: String? = null
    override val canControl get() = false

    private suspend fun api(base: String, params: Map<String, String>, cgi: String = "entry.cgi"): JSONObject {
        val u = "$base/webapi/$cgi".toHttpUrl().newBuilder().apply {
            params.forEach { (k, v) -> addQueryParameter(k, v) }
            sid?.let { addQueryParameter("_sid", it) }
        }.build()
        val o = JSONObject(Http.exec(client, Request.Builder().url(u).get().build()))
        if (!o.optBoolean("success")) throw java.io.IOException("DSM error ${o.optJSONObject("error")?.optInt("code")}")
        return o.optJSONObject("data") ?: JSONObject()
    }

    private suspend fun call(params: Map<String, String>): JSONObject = failover.run { base ->
        if (sid == null) {
            sid = api(base, mapOf("api" to "SYNO.API.Auth", "version" to "3", "method" to "login",
                "account" to config.username, "passwd" to config.password, "session" to "FileStation", "format" to "sid"),
                "auth.cgi").getString("sid")
        }
        try { api(base, params) } catch (e: java.io.IOException) { if (e !is com.severcontrol.net.ConnectionFailure) sid = null; throw e }
    }

    override suspend fun test(): String {
        call(mapOf("api" to "SYNO.FileStation.List", "version" to "2", "method" to "list_share"))
        return "Synology DSM (${failover.current})"
    }

    override suspend fun resources(): List<Resource> {
        val shares = call(mapOf("api" to "SYNO.FileStation.List", "version" to "2", "method" to "list_share"))
            .optJSONArray("shares") ?: return emptyList()
        return (0 until shares.length()).map { shares.getJSONObject(it) }.map {
            Resource("share/${it.optString("name")}", "share", it.optString("name"), status = "available")
        }
    }

    override suspend fun action(r: Resource, action: String) = throw UnsupportedOperationException("DSM shares can't be started or stopped")

    suspend fun listDir(path: String): List<FileEntry> {
        if (path == "/" || path.isEmpty()) return resources().map { FileEntry(it.name, "/${it.name}", true) }
        val files = call(mapOf("api" to "SYNO.FileStation.List", "version" to "2", "method" to "list",
            "folder_path" to path, "additional" to "size,time")).optJSONArray("files") ?: return emptyList()
        return (0 until files.length()).map { files.getJSONObject(it) }.map {
            FileEntry(it.optString("name"), it.optString("path"), it.optBoolean("isdir"),
                it.optJSONObject("additional")?.optLong("size") ?: 0)
        }
    }
}
