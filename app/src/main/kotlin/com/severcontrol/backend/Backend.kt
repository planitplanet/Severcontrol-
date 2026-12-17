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
}

fun ServerConfig.backend(): ServerBackend = when (type) {
    ServerType.PROXMOX -> PveBackend(this)
    ServerType.TRUENAS -> TrueNasBackend(this)
    ServerType.SYNOLOGY -> SynologyBackend(this)
}

abstract class BaseBackend(final override val config: ServerConfig) : ServerBackend {
    protected val client = Http.client(config.trustSelfSigned)
    val failover = Failover(config.urls)
}
