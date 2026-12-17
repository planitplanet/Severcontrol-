package com.severcontrol.files

import android.content.Context
import net.schmizz.sshj.transport.verification.HostKeyVerifier
import java.security.MessageDigest
import java.security.PublicKey

interface KnownHosts {
    fun get(hostPort: String): String?
    fun put(hostPort: String, fingerprint: String)
    fun remove(hostPort: String)
    fun all(): Map<String, String>
}

class PrefsKnownHosts(ctx: Context) : KnownHosts {
    private val p = ctx.getSharedPreferences("ssh_known_hosts", Context.MODE_PRIVATE)
    override fun get(hostPort: String) = p.getString(hostPort, null)
    override fun put(hostPort: String, fingerprint: String) = p.edit().putString(hostPort, fingerprint).apply()
    override fun remove(hostPort: String) = p.edit().remove(hostPort).apply()
    @Suppress("UNCHECKED_CAST") override fun all() = p.all.filterValues { it is String } as Map<String, String>
}

class HostKeyChanged(val host: String, val expected: String, val actual: String) :
    java.io.IOException("SSH host key for $host changed (was $expected, now $actual). If you reinstalled the server, forget the key in Settings > SSH hosts.")

fun fingerprint(key: PublicKey): String =
    "SHA256:" + java.util.Base64.getEncoder().withoutPadding()
        .encodeToString(MessageDigest.getInstance("SHA-256").digest(key.encoded)) + " (${key.algorithm})"

/** Trust on first use: the first key seen for host:port is stored; any different key later is refused. */
class TofuVerifier(private val store: KnownHosts) : HostKeyVerifier {
    override fun verify(hostname: String, port: Int, key: PublicKey): Boolean {
        val id = "$hostname:$port"; val fp = fingerprint(key); val known = store.get(id)
        if (known == null) { store.put(id, fp); return true }
        if (known != fp) throw HostKeyChanged(id, known, fp)
        return true
    }
    override fun findExistingAlgorithms(hostname: String, port: Int): List<String> = emptyList()
}
