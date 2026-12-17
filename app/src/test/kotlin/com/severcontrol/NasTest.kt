package com.severcontrol

import com.severcontrol.backend.*
import com.severcontrol.data.ServerConfig
import com.severcontrol.data.ServerType
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream

class NasTest {
    private val server = MockWebServer()
    @After fun stop() = server.shutdown()
    private fun url() = server.url("/").toString().trimEnd('/')

    private fun truenas(vararg extra: String) = TrueNasBackend(ServerConfig(name = "t", type = ServerType.TRUENAS, urls = listOf(*extra, url()), tokenSecret = "KEY"))
    private fun synology() = SynologyBackend(ServerConfig(name = "s", type = ServerType.SYNOLOGY, urls = listOf(url()), username = "u", password = "p"))

    @Test fun truenasListDownloadUploadMkdir() = runBlocking {
        server.start()
        server.enqueue(MockResponse().setBody("""[{"name":"d","path":"/mnt/p/d","type":"DIRECTORY","size":0},{"name":"f","path":"/mnt/p/f","type":"FILE","size":5}]"""))
        val tn = truenas()
        val l = tn.listDir("/mnt/p"); assertEquals(listOf(true, false), l.map { it.isDir })
        var r = server.takeRequest(); assertEquals("/api/v2.0/filesystem/listdir", r.path); assertEquals("Bearer KEY", r.getHeader("Authorization")); assertTrue(r.body.readUtf8().contains("/mnt/p"))

        server.enqueue(MockResponse().setBody("hello"))
        val out = ByteArrayOutputStream(); tn.download("/mnt/p/f", out); assertEquals("hello", out.toString())
        r = server.takeRequest(); assertEquals("/api/v2.0/filesystem/get", r.path); assertEquals("\"/mnt/p/f\"", r.body.readUtf8())

        server.enqueue(MockResponse().setBody("null"))
        tn.upload("/mnt/p/", "new.txt", "DATA".byteInputStream())
        r = server.takeRequest(); assertEquals("/api/v2.0/filesystem/put", r.path); assertTrue(r.getHeader("Content-Type")!!.startsWith("multipart/form-data"))
        val body = r.body.readUtf8(); assertTrue(body.contains("name=\"data\"")); assertTrue(body.contains("/mnt/p/new.txt")); assertTrue(body.contains("DATA"))

        server.enqueue(MockResponse().setBody("null")); tn.mkdir("/mnt/p/x")
        assertEquals("/api/v2.0/filesystem/mkdir", server.takeRequest().path)
        try { tn.delete("/x"); fail() } catch (_: UnsupportedOperationException) {}
        assertFalse(tn.caps.delete); assertTrue(tn.caps.upload)
    }

    @Test fun truenasHttpErrorIsNotRetriedOnOtherAddresses() = runBlocking {
        server.start(); server.enqueue(MockResponse().setResponseCode(401).setBody("bad key"))
        try { truenas().test(); fail() } catch (e: com.severcontrol.net.ApiException) { assertEquals(401, e.code) }
    }

    @Test fun failoverSkipsDeadFirstAddress() = runBlocking {
        server.start(); server.enqueue(MockResponse().setBody("""{"version":"TrueNAS-24","hostname":"nas"}"""))
        val info = truenas("http://127.0.0.1:1").test(); assertTrue(info.contains("nas"))
    }

    private val dsm = object : Dispatcher() {
        val seen = mutableListOf<RecordedRequest>()
        override fun dispatch(request: RecordedRequest): MockResponse {
            seen += request; val api = request.requestUrl?.queryParameter("api")
            return when (api) {
                "SYNO.API.Auth" -> MockResponse().setBody("""{"success":true,"data":{"sid":"SID1"}}""")
                "SYNO.FileStation.Download" -> if (request.requestUrl?.queryParameter("path") == "/missing") MockResponse().setHeader("Content-Type", "application/json").setBody("""{"success":false}""")
                    else MockResponse().setHeader("Content-Type", "application/octet-stream").setBody("FILEBYTES")
                else -> MockResponse().setBody("""{"success":true,"data":{}}""")
            }
        }
    }

    @Test fun synologyUploadDownloadAndOps() = runBlocking {
        server.dispatcher = dsm; server.start(); val s = synology()
        val out = ByteArrayOutputStream(); s.download("/vol/a.txt", out); assertEquals("FILEBYTES", out.toString())
        s.upload("/vol", "b.txt", "XYZ".byteInputStream())
        val up = dsm.seen.last { it.requestUrl?.queryParameter("api") == "SYNO.FileStation.Upload" }
        assertEquals("SID1", up.requestUrl?.queryParameter("_sid")); val b = up.body.readUtf8()
        assertTrue(b.contains("name=\"path\"") && b.contains("overwrite") && b.contains("XYZ"))
        s.delete("/vol/a.txt"); s.rename("/vol/b.txt", "c.txt"); s.mkdir("/vol/newdir")
        val apis = dsm.seen.mapNotNull { it.requestUrl?.queryParameter("api") }
        assertTrue(apis.containsAll(listOf("SYNO.FileStation.Delete", "SYNO.FileStation.Rename", "SYNO.FileStation.CreateFolder")))
        val mk = dsm.seen.last { it.requestUrl?.queryParameter("api") == "SYNO.FileStation.CreateFolder" }
        assertEquals("/vol", mk.requestUrl?.queryParameter("folder_path")); assertEquals("newdir", mk.requestUrl?.queryParameter("name"))
        assertEquals(1, apis.count { it == "SYNO.API.Auth" })   // one login reused
    }

    @Test fun synologyDownloadJsonBodyIsAnError() = runBlocking {
        server.dispatcher = dsm; server.start()
        try { synology().download("/missing", ByteArrayOutputStream()); fail() } catch (e: java.io.IOException) { assertTrue(e.message!!.contains("refused")) }
    }
}
