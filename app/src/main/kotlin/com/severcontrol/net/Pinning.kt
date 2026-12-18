package com.severcontrol.net

import android.content.Context
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLEngine
import javax.net.ssl.X509ExtendedTrustManager

interface PinStore {
    fun get(id: String): String?
    fun put(id: String, fingerprint: String)
    fun remove(id: String)
    fun all(): Map<String, String>
}

class PrefsPinStore(ctx: Context) : PinStore {
    private val p = ctx.getSharedPreferences("cert_pins", Context.MODE_PRIVATE)
    override fun get(id: String) = p.getString(id, null)
    override fun put(id: String, fingerprint: String) = p.edit().putString(id, fingerprint).apply()
    override fun remove(id: String) = p.edit().remove(id).apply()
    @Suppress("UNCHECKED_CAST") override fun all() = p.all.filterValues { it is String } as Map<String, String>
}

/** Process-wide store, set by the Application. Self-signed trust refuses to work without it. */
object Pins { @Volatile var store: PinStore? = null }

object PinPolicy {
    fun fingerprint(leafDer: ByteArray) = MessageDigest.getInstance("SHA-256").digest(leafDer).joinToString(":") { "%02X".format(it) }

    /** Trust on first use: the first certificate for host:port is pinned; a different one later is refused. */
    fun verify(id: String, leafDer: ByteArray, store: PinStore) {
        val fp = fingerprint(leafDer); val known = store.get(id)
        if (known == null) { store.put(id, fp); return }
        if (known != fp) throw CertificateException("Certificate for $id changed (pinned $known, now $fp). If you replaced it on purpose, forget it in Settings > Pinned certificates.")
    }
}

/** For servers with self-signed certificates: pins the leaf certificate per host:port instead of trusting everything. */
class PinningTrustManager(private val store: PinStore) : X509ExtendedTrustManager() {
    private fun check(chain: Array<X509Certificate>?, host: String?, port: Int) {
        if (chain.isNullOrEmpty() || host == null) throw CertificateException("No certificate or peer to pin")
        PinPolicy.verify("$host:$port", chain[0].encoded, store)
    }
    override fun checkServerTrusted(chain: Array<X509Certificate>?, authType: String?, socket: Socket?) {
        val a = socket?.remoteSocketAddress as? InetSocketAddress
        check(chain, a?.hostString, a?.port ?: -1)
    }
    override fun checkServerTrusted(chain: Array<X509Certificate>?, authType: String?, engine: SSLEngine?) = check(chain, engine?.peerHost, engine?.peerPort ?: -1)
    override fun checkServerTrusted(chain: Array<X509Certificate>?, authType: String?) { throw CertificateException("Peer identity unknown; cannot pin") }
    override fun checkClientTrusted(chain: Array<X509Certificate>?, authType: String?, socket: Socket?) { throw CertificateException("Client certificates not supported") }
    override fun checkClientTrusted(chain: Array<X509Certificate>?, authType: String?, engine: SSLEngine?) { throw CertificateException("Client certificates not supported") }
    override fun checkClientTrusted(chain: Array<X509Certificate>?, authType: String?) { throw CertificateException("Client certificates not supported") }
    override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
}
