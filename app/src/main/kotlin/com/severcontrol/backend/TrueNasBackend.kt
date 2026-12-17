package com.severcontrol.backend

import com.severcontrol.data.*
import com.severcontrol.net.Http
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/** TrueNAS REST API v2.0 with an API key (Credentials > API Keys). */
class TrueNasBackend(config: ServerConfig) : BaseBackend(config), ServerBackend, NasOps {
    override val caps = FileCaps(download = true, upload = true, mkdir = true)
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

    override suspend fun listDir(path: String): List<FileEntry> {
        val a = JSONArray(call("POST", "filesystem/listdir", JSONObject().put("path", path)))
        return (0 until a.length()).map { a.getJSONObject(it) }.map {
            FileEntry(it.optString("name"), it.optString("path"), it.optString("type") == "DIRECTORY", it.optLong("size"))
        }
    }

    private suspend fun <T> req(build: (String) -> Request, handle: (okhttp3.Response) -> T): T = failover.run { base ->
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            try {
                client.newCall(build(base)).execute().use { r ->
                    if (!r.isSuccessful) throw com.severcontrol.net.ApiException(r.code, r.body?.string().orEmpty().take(300).ifBlank { r.message })
                    handle(r)
                }
            } catch (e: com.severcontrol.net.ApiException) { throw e
            } catch (e: java.io.IOException) { throw com.severcontrol.net.ConnectionFailure(e.message ?: "connection failed", e) }
        }
    }
    private fun auth(b: Request.Builder) = b.header("Authorization", "Bearer ${config.tokenSecret}")

    /** POST /filesystem/get with the path as a JSON string; the response body is the file. */
    override suspend fun download(path: String, out: java.io.OutputStream) {
        req({ base -> auth(Request.Builder().url("$base/api/v2.0/filesystem/get")).post(org.json.JSONObject.quote(path).toRequestBody(Http.JSON)).build() }) { it.body!!.byteStream().use { i -> i.copyTo(out) } }
    }

    /** POST /filesystem/put as multipart: `data` (JSON with path) then `file`. */
    override suspend fun upload(dir: String, name: String, input: java.io.InputStream) {
        val bytes = input.readBytes()
        val data = JSONObject().put("path", dir.trimEnd('/') + "/" + name).put("options", JSONObject().put("mode", 420)).toString()
        req({ base -> auth(Request.Builder().url("$base/api/v2.0/filesystem/put")).post(okhttp3.MultipartBody.Builder().setType(okhttp3.MultipartBody.FORM)
            .addFormDataPart("data", data).addFormDataPart("file", name, bytes.toRequestBody("application/octet-stream".toMediaType())).build()).build() }) { }
    }

    override suspend fun mkdir(path: String) { call("POST", "filesystem/mkdir", JSONObject().put("path", path)) }
    override suspend fun delete(path: String) { throw UnsupportedOperationException("TrueNAS has no file delete API; use the web UI or a shell") }
    override suspend fun rename(path: String, newName: String) { throw UnsupportedOperationException("TrueNAS has no file rename API") }
}
