package com.severcontrol.data

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

enum class ServerType(val label: String) {
    PROXMOX("Proxmox VE"), TRUENAS("TrueNAS"), SYNOLOGY("Synology DSM")
}

data class ServerConfig(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val type: ServerType = ServerType.PROXMOX,
    /** Addresses tried in order; first reachable wins. */
    val urls: List<String>,
    val tokenId: String = "",
    val tokenSecret: String = "",
    val username: String = "",
    val password: String = "",
    val trustSelfSigned: Boolean = false,
    val sshUser: String = "",
    val sshPassword: String = "",
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("type", type.name)
        .put("urls", JSONArray(urls))
        .put("tokenId", tokenId).put("tokenSecret", tokenSecret)
        .put("username", username).put("password", password)
        .put("trustSelfSigned", trustSelfSigned)
        .put("sshUser", sshUser).put("sshPassword", sshPassword)

    companion object {
        fun fromJson(o: JSONObject): ServerConfig {
            // Older single-address configs stored "url".
            val urls = o.optJSONArray("urls")?.let { a -> (0 until a.length()).map { a.getString(it) } }
                ?: listOfNotNull(o.optString("url").ifBlank { null })
            return ServerConfig(
                id = o.optString("id").ifBlank { UUID.randomUUID().toString() },
                name = o.optString("name"),
                type = runCatching { ServerType.valueOf(o.optString("type", "PROXMOX")) }.getOrDefault(ServerType.PROXMOX),
                urls = urls,
                tokenId = o.optString("tokenId"), tokenSecret = o.optString("tokenSecret"),
                username = o.optString("username"), password = o.optString("password"),
                trustSelfSigned = o.optBoolean("trustSelfSigned"),
                sshUser = o.optString("sshUser"), sshPassword = o.optString("sshPassword"),
            )
        }
    }
}

data class Resource(
    val id: String,
    val kind: String,          // qemu, lxc, node, storage, pool, service, share
    val name: String,
    val node: String = "",
    val vmid: Int? = null,
    val status: String = "",
    val cpu: Double = 0.0,
    val mem: Long = 0, val maxMem: Long = 0,
    val disk: Long = 0, val maxDisk: Long = 0,
    val uptime: Long = 0,
) {
    val isGuest get() = kind == "qemu" || kind == "lxc"
    val running get() = status.equals("running", true)
}

data class TaskInfo(val id: String, val node: String, val type: String, val user: String,
                    val start: Long, val status: String)

data class FileEntry(val name: String, val path: String, val isDir: Boolean, val size: Long = 0, val modified: Long = 0)

/** Where files are read from. */
sealed class FileSource(val label: String) {
    data class PveStorage(val node: String) : FileSource("$node · Storage (API)")
    data class NodeShell(val node: String) : FileSource("$node · Files (SFTP)")
    data class Lxc(val node: String, val vmid: Int, val name: String) : FileSource("CT $vmid $name")
    data class GuestSftp(val host: String, val name: String) : FileSource("VM $name (SFTP)")
    object Nas : FileSource("Shares")
}
