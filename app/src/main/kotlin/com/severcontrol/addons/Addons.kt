package com.severcontrol.addons

import android.content.Context
import app.cash.quickjs.QuickJs
import com.severcontrol.net.Http
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class AddonManifest(val id: String, val name: String, val version: String,
                         val description: String, val permissions: List<String>, val hosts: List<String>) {
    companion object {
        fun parse(json: String): AddonManifest {
            val o = JSONObject(json)
            val id = o.getString("id")
            require(Regex("[a-z0-9][a-z0-9._-]{0,63}").matches(id)) { "Invalid add-on id" }
            fun list(k: String) = o.optJSONArray(k)?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList()
            return AddonManifest(id, o.getString("name"), o.getString("version"), o.optString("description"),
                list("permissions"), list("hosts"))
        }
    }
}

data class AddonCommand(val addonId: String, val id: String, val title: String)

/** What a JS add-on can call. Only what its manifest permissions allow. */
interface HostApi {
    fun log(msg: String)
    fun servers(): String
    fun httpGet(url: String): String
    fun resources(): String
}

/**
 * Add-ons are folders in filesDir/addons/<id> holding manifest.json and main.js. main.js defines
 * `addon = { commands: [{id, title}], run(id) { return "text shown to the user"; } }`.
 * They run in QuickJS: no Android or filesystem access, only [HostApi].
 */
class AddonManager(private val ctx: Context, private val serversJson: () -> String, private val resourcesJson: () -> String = { "[]" }) {
    private val root get() = File(ctx.filesDir, "addons").apply { mkdirs() }
    private val prefs = ctx.getSharedPreferences("addons", Context.MODE_PRIVATE)

    fun installed(): List<AddonManifest> = root.listFiles().orEmpty().mapNotNull {
        runCatching { AddonManifest.parse(File(it, "manifest.json").readText()) }.getOrNull()
    }
    fun enabled(id: String) = prefs.getBoolean("on_$id", false)
    fun setEnabled(id: String, on: Boolean) = prefs.edit().putBoolean("on_$id", on).apply()
    fun uninstall(id: String) { File(root, id).deleteRecursively(); prefs.edit().remove("on_$id").apply() }

    /** Fetches manifest.json + main.js from a GitHub repo ("owner/repo"). New add-ons start disabled. */
    suspend fun installFromGithub(repo: String): AddonManifest {
        require(Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+").matches(repo)) { "Use owner/repo" }
        val c = Http.client(false)
        fun raw(f: String) = "https://raw.githubusercontent.com/$repo/HEAD/$f"
        val manifestTxt = Http.exec(c, Request.Builder().url(raw("manifest.json")).build())
        val m = AddonManifest.parse(manifestTxt)
        val js = Http.exec(c, Request.Builder().url(raw("main.js")).build())
        require(js.length <= 256 * 1024 && manifestTxt.length <= 16 * 1024) { "Add-on files are too large" }
        File(root, m.id).apply { mkdirs() }.also {
            File(it, "manifest.json").writeText(manifestTxt); File(it, "main.js").writeText(js)
        }
        return m
    }

    private fun api(m: AddonManifest, log: (String) -> Unit) = object : HostApi {
        override fun log(msg: String) = log("[${m.id}] $msg")
        override fun servers(): String {
            if ("servers" !in m.permissions) throw SecurityException("Add-on lacks 'servers' permission")
            // Never expose credentials to add-ons.
            val a = JSONArray(serversJson())
            return JSONArray((0 until a.length()).map { a.getJSONObject(it).let { s ->
                JSONObject().put("id", s.optString("id")).put("name", s.optString("name")).put("type", s.optString("type"))
            } }).toString()
        }
        override fun resources(): String {
            if ("resources" !in m.permissions) throw SecurityException("Add-on lacks 'resources' permission")
            return resourcesJson()
        }
        override fun httpGet(url: String): String {
            if ("network" !in m.permissions) throw SecurityException("Add-on lacks 'network' permission")
            val uri = android.net.Uri.parse(url)
            if (uri.scheme != "https") throw SecurityException("Add-ons may only use https")
            val host = uri.host ?: throw SecurityException("Bad URL")
            if (host !in m.hosts) throw SecurityException("Host not declared in manifest: $host")
            return Http.client(false).newCall(Request.Builder().url(url).build()).execute().use { it.body?.string().orEmpty() }
        }
    }

    private fun <T> withJs(m: AddonManifest, log: (String) -> Unit, block: (QuickJs) -> T): T {
        val js = File(root, "${m.id}/main.js").readText()
        QuickJs.create().use { q ->
            q.set("host", HostApi::class.java, api(m, log))
            q.evaluate(js, "main.js")
            return block(q)
        }
    }

    fun commands(log: (String) -> Unit = {}): List<AddonCommand> = installed().filter { enabled(it.id) }.flatMap { m ->
        runCatching {
            withJs(m, log) { q ->
                val a = JSONArray(q.evaluate("JSON.stringify(addon.commands)") as String)
                (0 until a.length()).map { a.getJSONObject(it) }.map { AddonCommand(m.id, it.getString("id"), it.getString("title")) }
            }
        }.getOrElse { log("[${m.id}] failed to load: ${it.message}"); emptyList() }
    }

    fun run(cmd: AddonCommand, log: (String) -> Unit = {}): String {
        val m = installed().first { it.id == cmd.addonId }
        return withJs(m, log) { q -> q.evaluate("String(addon.run(${JSONObject.quote(cmd.id)}))").toString() }
    }
}
