package com.severcontrol

import com.severcontrol.net.*
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HeldCertificate
import okhttp3.tls.HandshakeCertificates
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** Real TLS handshakes against a self-signed server, through the same client the backends use. */
class TlsPinTest {
    private class Mem : PinStore {
        val m = mutableMapOf<String, String>()
        override fun get(id: String) = m[id]; override fun put(id: String, fingerprint: String) { m[id] = fingerprint }
        override fun remove(id: String) { m.remove(id) }; override fun all() = m.toMap()
    }
    private val store = Mem(); private val server = MockWebServer()
    @Before fun setUp() {
        Pins.store = store
        val cert = HeldCertificate.Builder().commonName("localhost").addSubjectAlternativeName("localhost").build()
        server.useHttps(HandshakeCertificates.Builder().heldCertificate(cert).build().sslSocketFactory(), false)
        server.start()
    }
    @After fun tearDown() { server.shutdown(); Pins.store = null }

    private fun get() = runBlocking { Http.exec(Http.client(true), Request.Builder().url(server.url("/")).build()) }

    @Test fun firstConnectionPinsThenSameCertWorks() {
        server.enqueue(MockResponse().setBody("one")); server.enqueue(MockResponse().setBody("two"))
        assertEquals("one", get()); assertEquals(1, store.all().size)
        assertEquals("two", get())
    }

    @Test fun changedCertificateIsRefused() {
        server.enqueue(MockResponse().setBody("x"))
        store.put("localhost:${server.port}", "00:11")   // pinned to some other certificate
        try { get(); fail("should have refused") } catch (e: java.io.IOException) { assertTrue(generateSequence<Throwable>(e) { it.cause }.any { it.message?.contains("changed") == true }) }
    }

    @Test fun untrustedCertWithoutPinningIsRejected() {
        server.enqueue(MockResponse().setBody("x"))
        try { runBlocking { Http.exec(Http.client(false), Request.Builder().url(server.url("/")).build()) }; fail() } catch (_: java.io.IOException) {}
    }
}
