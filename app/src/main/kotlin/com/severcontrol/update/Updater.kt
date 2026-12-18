package com.severcontrol.update

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.severcontrol.net.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

data class Release(val version: String, val notes: String, val apkUrl: String, val sha256Url: String?)

object Updater {
    /** Compares dotted versions ("0.10.0" > "0.9.2"); ignores a leading v and suffixes like -debug. */
    fun isNewer(remote: String, local: String): Boolean {
        fun parts(v: String) = v.trim().removePrefix("v").substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
        val a = parts(remote); val b = parts(local)
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    fun parse(json: String): Release? {
        val o = JSONObject(json)
        val assets = o.optJSONArray("assets") ?: return null
        var apk: String? = null; var sha: String? = null
        for (i in 0 until assets.length()) {
            val a = assets.getJSONObject(i); val n = a.optString("name"); val u = a.optString("browser_download_url")
            if (n.endsWith(".apk") && apk == null) apk = u
            if (n.endsWith(".sha256")) sha = u
        }
        return Release(o.optString("tag_name"), o.optString("body"), apk ?: return null, sha)
    }

    suspend fun latest(repo: String): Release? {
        val c = Http.client(false)
        val txt = Http.exec(c, Request.Builder().url("https://api.github.com/repos/$repo/releases/latest")
            .header("Accept", "application/vnd.github+json").build())
        return parse(txt)
    }

    /** Downloads the APK, verifies SHA-256 when the release publishes one, returns the file. */
    suspend fun download(ctx: Context, r: Release, onProgress: (Float) -> Unit): File = withContext(Dispatchers.IO) {
        val c = Http.client(false)
        val dir = File(ctx.cacheDir, "updates").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
        val f = File(dir, "severcontrol-${r.version}.apk")
        val md = MessageDigest.getInstance("SHA-256")
        c.newCall(Request.Builder().url(r.apkUrl).build()).execute().use { resp ->
            if (!resp.isSuccessful) throw java.io.IOException("Download failed: HTTP ${resp.code}")
            val body = resp.body!!; val total = body.contentLength().toFloat()
            body.byteStream().use { input -> f.outputStream().use { out ->
                val buf = ByteArray(64 * 1024); var done = 0L
                while (true) {
                    val n = input.read(buf); if (n < 0) break
                    out.write(buf, 0, n); md.update(buf, 0, n); done += n
                    if (total > 0) onProgress(done / total)
                }
            } }
        }
        r.sha256Url?.let { u ->
            val expected = Http.exec(c, Request.Builder().url(u).build()).trim().substringBefore(' ').lowercase()
            val actual = md.digest().joinToString("") { "%02x".format(it) }
            if (expected != actual) { f.delete(); throw java.io.IOException("Checksum mismatch; update discarded") }
        }
        f
    }

    /** Returns false (after opening the system setting) when the user still has to allow installs from this app. */
    fun install(ctx: Context, apk: File): Boolean {
        if (!ctx.packageManager.canRequestPackageInstalls()) {
            ctx.startActivity(Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, android.net.Uri.parse("package:${ctx.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return false
        }
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", apk)
        ctx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
        return true
    }
}
