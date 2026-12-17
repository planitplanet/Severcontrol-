package com.severcontrol.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class QuickCommand(val name: String, val command: String)

object QuickCommandCodec {
    val defaults = listOf(QuickCommand("Uptime", "uptime"), QuickCommand("Disk usage", "df -h"), QuickCommand("Memory", "free -h"), QuickCommand("Top 10 by CPU", "ps aux --sort=-%cpu | head -n 11"))
    fun encode(l: List<QuickCommand>) = JSONArray(l.map { JSONObject().put("name", it.name).put("command", it.command) }).toString()
    fun decode(s: String?): List<QuickCommand> {
        if (s == null) return defaults
        return runCatching { JSONArray(s).let { a -> (0 until a.length()).map { a.getJSONObject(it) }.map { QuickCommand(it.getString("name"), it.getString("command")) } } }.getOrDefault(defaults)
    }
}

class QuickCommandStore(ctx: Context) {
    private val p = ctx.getSharedPreferences("quick_commands", Context.MODE_PRIVATE)
    fun load() = QuickCommandCodec.decode(p.getString("list", null))
    fun save(l: List<QuickCommand>) = p.edit().putString("list", QuickCommandCodec.encode(l)).apply()
}
