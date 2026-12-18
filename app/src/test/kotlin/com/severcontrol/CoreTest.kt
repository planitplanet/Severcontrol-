package com.severcontrol

import com.severcontrol.addons.AddonManifest
import com.severcontrol.data.*
import com.severcontrol.net.ConnectionFailure
import com.severcontrol.net.Failover
import com.severcontrol.ui.normalizeUrl
import com.severcontrol.update.Updater
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CoreTest {
    @Test fun failoverUsesFirstThatWorks() = runBlocking {
        val tried = mutableListOf<String>()
        val f = Failover(listOf("a", "b", "c"))
        val r = f.run { u -> tried += u; if (u == "c") "ok-$u" else throw ConnectionFailure("down $u") }
        assertEquals("ok-c", r); assertEquals(listOf("a", "b", "c"), tried)
        assertEquals("c", f.current)
    }

    @Test fun failoverStaysOnWorkingAddressThenReturnsToPrimary() = runBlocking {
        var t = 0L; var primaryUp = false
        val f = Failover(listOf("a", "b"), stickyMs = 1000) { t }
        val calls = mutableListOf<String>()
        suspend fun go() = f.run { u -> calls += u; if (u == "a" && !primaryUp) throw ConnectionFailure("down") else u }
        assertEquals("b", go())               // a fails, b works
        calls.clear(); t = 500
        assertEquals("b", go()); assertEquals(listOf("b"), calls)   // sticky: no wasted probe of a
        primaryUp = true; calls.clear(); t = 2000
        assertEquals("a", go())               // re-probe from top, primary is back
    }

    @Test fun failoverFailsWhenAllDown() = runBlocking {
        val f = Failover(listOf("a", "b"))
        try { f.run<String> { throw ConnectionFailure("x") }; fail() } catch (e: java.io.IOException) { assertTrue(e.message!!.contains("2 address")) }
    }

    @Test fun nonConnectionIoErrorAlsoFailsOver() = runBlocking {
        val f = Failover(listOf("a", "b"))
        assertEquals("b", f.run { if (it == "a") throw java.io.IOException("boom") else it })
    }

    @Test fun versionCompare() {
        assertTrue(Updater.isNewer("v0.10.0", "0.9.2")); assertTrue(Updater.isNewer("1.0.0", "0.2.0"))
        assertFalse(Updater.isNewer("0.2.0", "0.2.0")); assertFalse(Updater.isNewer("v0.1.9", "0.2.0-debug"))
    }

    @Test fun releaseParsing() {
        val r = Updater.parse("""{"tag_name":"v0.3.0","body":"notes","assets":[{"name":"a.apk.sha256","browser_download_url":"u2"},{"name":"a.apk","browser_download_url":"u1"}]}""")!!
        assertEquals("u1", r.apkUrl); assertEquals("u2", r.sha256Url); assertNull(Updater.parse("""{"tag_name":"v1","assets":[]}"""))
    }

    @Test fun urlNormalizing() {
        assertEquals("https://10.0.0.5:8006", normalizeUrl("10.0.0.5", ServerType.PROXMOX))
        assertEquals("http://nas.lan:5000", normalizeUrl("http://nas.lan", ServerType.SYNOLOGY))
        assertEquals("https://[fd00::1]:8006", normalizeUrl("fd00::1".let { "[$it]" }, ServerType.PROXMOX))
        assertNull(normalizeUrl("ftp://x", ServerType.PROXMOX)); assertNull(normalizeUrl("  ", ServerType.PROXMOX))
    }

    @Test fun legacySingleUrlMigrates() {
        val c = ServerConfig.fromJson(JSONObject("""{"id":"1","name":"n","url":"https://h:8006"}"""))
        assertEquals(listOf("https://h:8006"), c.urls); assertEquals(ServerType.PROXMOX, c.type)
        assertEquals(c, ServerConfig.fromJson(c.toJson()))
    }

    @Test fun addonManifestValidation() {
        val m = AddonManifest.parse("""{"id":"hello","name":"Hello","version":"1.0.0","permissions":["servers"]}""")
        assertEquals(listOf("servers"), m.permissions)
        try { AddonManifest.parse("""{"id":"../evil","name":"x","version":"1"}"""); fail() } catch (_: IllegalArgumentException) {}
    }
}

class TofuTest {
    private class Mem : com.severcontrol.files.KnownHosts {
        val m = mutableMapOf<String, String>()
        override fun get(hostPort: String) = m[hostPort]
        override fun put(hostPort: String, fingerprint: String) { m[hostPort] = fingerprint }
        override fun remove(hostPort: String) { m.remove(hostPort) }
        override fun all() = m.toMap()
    }
    private fun key(): java.security.PublicKey = java.security.KeyPairGenerator.getInstance("RSA").apply { initialize(1024) }.generateKeyPair().public

    @Test fun trustsFirstThenRejectsChange() {
        val store = Mem(); val v = com.severcontrol.files.TofuVerifier(store)
        val k1 = key(); val k2 = key()
        assertTrue(v.verify("h", 22, k1)); assertTrue(v.verify("h", 22, k1))
        try { v.verify("h", 22, k2); fail() } catch (e: com.severcontrol.files.HostKeyChanged) { assertTrue(e.message!!.contains("changed")) }
        assertTrue(v.verify("other", 22, k2))              // different host is independent
        store.remove("h:22"); assertTrue(v.verify("h", 22, k2))   // forgetting allows re-trust
    }
}

class FailoverHttpTest {
    @Test fun clientErrorsPropagateButServerErrorsFailOver() = runBlocking {
        val f = Failover(listOf("a", "b"))
        try { f.run<String> { throw com.severcontrol.net.ApiException(401, "no") }; fail() } catch (e: com.severcontrol.net.ApiException) { assertEquals(401, e.code) }
        assertEquals("b", Failover(listOf("a", "b")).run { if (it == "a") throw com.severcontrol.net.ApiException(502, "bad gateway") else it })
    }
}

class PinTest {
    private class Mem : com.severcontrol.net.PinStore {
        val m = mutableMapOf<String, String>()
        override fun get(id: String) = m[id]; override fun put(id: String, fingerprint: String) { m[id] = fingerprint }
        override fun remove(id: String) { m.remove(id) }; override fun all() = m.toMap()
    }
    @Test fun pinsFirstThenRejectsChange() {
        val s = Mem(); val a = byteArrayOf(1, 2, 3); val b = byteArrayOf(9, 9)
        com.severcontrol.net.PinPolicy.verify("h:8006", a, s); com.severcontrol.net.PinPolicy.verify("h:8006", a, s)
        try { com.severcontrol.net.PinPolicy.verify("h:8006", b, s); fail() } catch (e: java.security.cert.CertificateException) { assertTrue(e.message!!.contains("changed")) }
        com.severcontrol.net.PinPolicy.verify("other:8006", b, s)          // other nodes have their own certs
        s.remove("h:8006"); com.severcontrol.net.PinPolicy.verify("h:8006", b, s)
    }
    @Test fun fingerprintFormat() { val f = com.severcontrol.net.PinPolicy.fingerprint(byteArrayOf(1)); assertEquals(95, f.length); assertEquals(f.uppercase(), f) }
}
