package com.severcontrol.backend

import com.severcontrol.data.*
import com.severcontrol.net.Failover
import com.severcontrol.net.Http

interface ServerBackend {
    val config: ServerConfig
    suspend fun test(): String
    suspend fun resources(): List<Resource>
    /** action: start, stop, shutdown, reboot (guests) or start/stop (services). */
    suspend fun action(r: Resource, action: String)
    suspend fun tasks(): List<TaskInfo> = emptyList()
    /** Other addresses of the same system, discovered from the server itself. */
    suspend fun discoverAddresses(): List<String> = emptyList()
    val canControl: Boolean get() = true
    /** Address currently in use (shows failover working); null until the first successful call. */
    val currentAddress: String? get() = null
}

/** File operations a NAS backend supports. Unsupported ones throw [UnsupportedOperationException]. */
data class FileCaps(val download: Boolean = false, val upload: Boolean = false, val delete: Boolean = false,
                    val mkdir: Boolean = false, val rename: Boolean = false, val edit: Boolean = false) {
    companion object { val NONE = FileCaps(); val ALL = FileCaps(true, true, true, true, true, true) }
}

interface NasOps {
    val caps: FileCaps
    suspend fun listDir(path: String): List<FileEntry>
    suspend fun download(path: String, out: java.io.OutputStream)
    suspend fun upload(dir: String, name: String, input: java.io.InputStream)
    suspend fun delete(path: String)
    suspend fun mkdir(path: String)
    suspend fun rename(path: String, newName: String)
}

fun ServerConfig.backend(): ServerBackend = when (type) {
    ServerType.PROXMOX -> PveBackend(this)
    ServerType.TRUENAS -> TrueNasBackend(this)
    ServerType.SYNOLOGY -> SynologyBackend(this)
}

abstract class BaseBackend(final override val config: ServerConfig) : ServerBackend {
    override val currentAddress: String? get() = failover.current
    protected val client = Http.client(config.trustSelfSigned)
    val failover = Failover(config.urls)
}
