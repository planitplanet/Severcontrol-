package com.severcontrol.backend

import com.severcontrol.data.*
import com.severcontrol.net.Http
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/** Synology DSM Web API (FileStation + DSM info). Log in with a DSM account. */
class SynologyBackend(config: ServerConfig) : BaseBackend(config), ServerBackend, NasOps {
    override val caps = FileCaps(download = true, upload = true, delete = true, mkdir = true, rename = true)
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

    override suspend fun listDir(path: String): List<FileEntry> {
        if (path == "/" || path.isEmpty()) return resources().map { FileEntry(it.name, "/${it.name}", true) }
        val files = call(mapOf("api" to "SYNO.FileStation.List", "version" to "2", "method" to "list",
            "folder_path" to path, "additional" to "size,time")).optJSONArray("files") ?: return emptyList()
        return (0 until files.length()).map { files.getJSONObject(it) }.map {
            FileEntry(it.optString("name"), it.optString("path"), it.optBoolean("isdir"),
                it.optJSONObject("additional")?.optLong("size") ?: 0)
        }
    }

    private suspend fun ensureSid(): String = failover.run { base ->
        sid ?: api(base, mapOf("api" to "SYNO.API.Auth", "version" to "3", "method" to "login", "account" to config.username, "passwd" to config.password,
            "session" to "FileStation", "format" to "sid"), "auth.cgi").getString("sid").also { sid = it }
    }

    private suspend fun <T> raw(build: (String, String) -> Request, handle: (okhttp3.Response) -> T): T {
        val s = ensureSid()
        return failover.run { base ->
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                try { client.newCall(build(base, s)).execute().use { r ->
                    if (!r.isSuccessful) throw com.severcontrol.net.ApiException(r.code, r.message)
                    handle(r) } }
                catch (e: com.severcontrol.net.ApiException) { throw e }
                catch (e: java.io.IOException) { throw com.severcontrol.net.ConnectionFailure(e.message ?: "connection failed", e) }
            }
        }
    }

    private fun url(base: String, s: String, params: Map<String, String>) = "$base/webapi/entry.cgi".toHttpUrl().newBuilder().apply {
        params.forEach { (k, v) -> addQueryParameter(k, v) }; addQueryParameter("_sid", s) }.build()

    override suspend fun download(path: String, out: java.io.OutputStream) {
        raw({ b, s -> Request.Builder().url(url(b, s, mapOf("api" to "SYNO.FileStation.Download", "version" to "2", "method" to "download", "path" to path, "mode" to "download"))).get().build() }) { r ->
            // DSM reports failures as a JSON body with success=false, not an HTTP error.
            if (r.header("Content-Type")?.contains("json") == true) throw java.io.IOException("DSM refused the download: " + r.body?.string()?.take(200))
            r.body!!.byteStream().use { it.copyTo(out) }
        }
    }

    override suspend fun upload(dir: String, name: String, input: java.io.InputStream) {
        val bytes = input.readBytes()
        raw({ b, s -> Request.Builder().url(url(b, s, mapOf("api" to "SYNO.FileStation.Upload", "version" to "2", "method" to "upload")))
            .post(okhttp3.MultipartBody.Builder().setType(okhttp3.MultipartBody.FORM).addFormDataPart("path", dir).addFormDataPart("create_parents", "true")
                .addFormDataPart("overwrite", "true").addFormDataPart("file", name, bytes.toRequestBody("application/octet-stream".toMediaType())).build()).build() }) { r ->
            val o = JSONObject(r.body!!.string()); if (!o.optBoolean("success")) throw java.io.IOException("DSM upload failed: ${o.optJSONObject("error")?.optInt("code")}")
        }
    }

    override suspend fun delete(path: String) { call(mapOf("api" to "SYNO.FileStation.Delete", "version" to "1", "method" to "delete", "path" to path)) }
    override suspend fun mkdir(path: String) { call(mapOf("api" to "SYNO.FileStation.CreateFolder", "version" to "2", "method" to "create", "folder_path" to path.substringBeforeLast('/', "/").ifEmpty { "/" }, "name" to path.substringAfterLast('/'), "force_parent" to "true")) }
    override suspend fun rename(path: String, newName: String) { call(mapOf("api" to "SYNO.FileStation.Rename", "version" to "2", "method" to "rename", "path" to path, "name" to newName)) }
}
