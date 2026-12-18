package com.severcontrol.data

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import org.json.JSONArray

class ServerStore(context: Context) {
    private val prefs = open(context)

    private fun create(context: Context) = EncryptedSharedPreferences.create(
        context, "servers",
        MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
    )

    /** The Keystore key can become unusable (restore from backup, some OEM bugs). Rather than crash on every launch, start with an empty list. */
    private fun open(context: Context) = try { create(context) } catch (e: Exception) {
        context.deleteSharedPreferences("servers"); create(context)
    }

    fun load(): List<ServerConfig> {
        val raw = prefs.getString("list", null) ?: return emptyList()
        val a = JSONArray(raw)
        return (0 until a.length()).map { ServerConfig.fromJson(a.getJSONObject(it)) }
    }

    fun save(list: List<ServerConfig>) {
        prefs.edit().putString("list", JSONArray(list.map { it.toJson() }).toString()).apply()
    }

    var activeId: String?
        get() = prefs.getString("active", null)
        set(v) = prefs.edit().putString("active", v).apply()
}
