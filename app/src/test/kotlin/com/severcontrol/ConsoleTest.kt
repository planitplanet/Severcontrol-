package com.severcontrol

import com.severcontrol.console.*
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class TermScreenTest {
    private fun scr(c: Int = 20, r: Int = 5) = TermScreen(c, r)
    private fun TermScreen.say(s: String) = feed(s.toByteArray())

    @Test fun textAndNewlines() { val s = scr(); s.say("hi\r\nyo"); assertEquals("hi", s.line(0).text()); assertEquals("yo", s.line(1).text()); assertEquals(2, s.cx) }
    @Test fun cursorMoveAndOverwrite() { val s = scr(); s.say("abcdef\u001b[3D\u001b[1;1HX"); assertEquals("Xbcdef", s.line(0).text()) }
    @Test fun eraseLineAndDisplay() { val s = scr(); s.say("abc\r\ndef\u001b[1;2H\u001b[K"); assertEquals("a", s.line(0).text()); s.say("\u001b[2J"); assertEquals("", s.text().replace("\n", "")) }
    @Test fun wrapsAtEdge() { val s = scr(4, 3); s.say("abcdef"); assertEquals("abcd", s.line(0).text()); assertEquals("ef", s.line(1).text()) }
    @Test fun scrollsIntoScrollback() { val s = scr(5, 2); s.say("a\r\nb\r\nc"); assertEquals(1, s.scrollback.size); assertEquals("a", s.scrollback.first().text()); assertEquals("b", s.line(0).text()) }
    @Test fun colours() { val s = scr(); s.say("\u001b[31mR\u001b[0mN\u001b[38;5;200mX\u001b[38;2;1;2;3mY"); assertEquals(1, s.line(0).fg[0]); assertEquals(TermScreen.DEFAULT, s.line(0).fg[1]); assertEquals(200, s.line(0).fg[2]); assertEquals(TermScreen.RGB or 0x010203, s.line(0).fg[3]) }
    @Test fun utf8SplitAcrossFeeds() { val s = scr(); val b = "é€".toByteArray(); s.feed(b.copyOfRange(0, 1)); s.feed(b.copyOfRange(1, b.size)); assertEquals("é€", s.line(0).text()) }
    @Test fun altScreenRestoresMain() { val s = scr(); s.say("main\u001b[?1049hALT"); assertEquals("ALT", s.line(0).text()); s.say("\u001b[?1049l"); assertEquals("main", s.line(0).text()) }
    @Test fun oscIsIgnored() { val s = scr(); s.say("\u001b]0;title\u0007ok"); assertEquals("ok", s.line(0).text()) }
    @Test fun cursorPositionReport() { val out = StringBuilder(); val s = TermScreen(10, 5) { out.append(it) }; s.say("ab\u001b[6n"); assertEquals("\u001b[1;3R", out.toString()) }
    @Test fun deleteAndInsertChars() { val s = scr(); s.say("abcdef\u001b[1;2H\u001b[2P"); assertEquals("adef", s.line(0).text()); s.say("\u001b[1;2H\u001b[1@Z"); assertEquals("aZdef", s.line(0).text()) }
    @Test fun scrollRegion() { val s = scr(5, 4); s.say("1\r\n2\r\n3\r\n4\u001b[2;3r\u001b[3;1H\n"); assertEquals("1", s.line(0).text()); assertEquals("3", s.line(1).text()); assertEquals("4", s.line(3).text()) }
    @Test fun resizeKeepsContent() { val s = scr(10, 5); s.say("hello"); s.resize(6, 3); assertEquals("hello", s.line(0).text()); assertEquals(3, s.rows) }
    @Test fun protocolFrames() {
        assertEquals("0:3:ls\n".replace("ls\n", "ls\n"), TermProxyProtocol.input("ls\n")); assertEquals("1:80:24:", TermProxyProtocol.resize(80, 24))
        assertEquals("0:2:é", TermProxyProtocol.input("é")); assertTrue(TermProxyProtocol.isOk("OK".toByteArray())); assertFalse(TermProxyProtocol.isOk("NO".toByteArray()))
    }
}

class RfbTest {
    @Test fun vncAuthIsDesWithReversedKey() {
        // Known vector: password "password", challenge of zeros round-trips through DES decrypt with same key.
        val ch = ByteArray(16) { it.toByte() }
        val enc = RfbClient.encryptChallenge(ch, "password")
        assertEquals(16, enc.size); assertFalse(enc.contentEquals(ch))
        val key = ByteArray(8) { i -> val b = "password".toByteArray()[i].toInt() and 0xff; (Integer.reverse(b) ushr 24).toByte() }
        val c = javax.crypto.Cipher.getInstance("DES/ECB/NoPadding"); c.init(javax.crypto.Cipher.DECRYPT_MODE, javax.crypto.spec.SecretKeySpec(key, "DES"))
        assertArrayEquals(ch, c.doFinal(enc))
    }

    @Test fun handshakeAndRawUpdateAgainstFakeServer() {
        val toClient = ByteQueue(); val sent = CopyOnWriteArrayList<ByteArray>()
        val frameLatch = CountDownLatch(1); var gotPixels: IntArray? = null; var gotW = 0; var err: String? = null
        val challenge = ByteArray(16) { (it * 3).toByte() }
        val client = RfbClient(toClient, { sent.add(it) }, "secret", object : RfbListener {
            override fun onConnected(name: String) { assertEquals("vm", name) }
            override fun onFrame(w: Int, h: Int, pixels: IntArray) { gotW = w; gotPixels = pixels.copyOf(); frameLatch.countDown() }
            override fun onError(msg: String) { err = msg; frameLatch.countDown() }
        })
        // Server speaks first: version, security types [VNC auth], challenge, OK, ServerInit(2x2, name "vm"), then an update.
        toClient.push("RFB 003.008\n".toByteArray()); toClient.push(byteArrayOf(1, 2)); toClient.push(challenge); toClient.push(RfbClient.u32(0))
        toClient.push(RfbClient.u16(2) + RfbClient.u16(2) + ByteArray(16) + RfbClient.u32(2) + "vm".toByteArray())
        client.start()
        Thread.sleep(300)
        val px = byteArrayOf(0x03, 0x02, 0x01, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0)  // pixel0 B=3 G=2 R=1 ...
        toClient.push(byteArrayOf(0, 0) + RfbClient.u16(1) + RfbClient.u16(0) + RfbClient.u16(0) + RfbClient.u16(2) + RfbClient.u16(2) + RfbClient.u32(0) + px)
        assertTrue(frameLatch.await(5, TimeUnit.SECONDS)); assertNull(err)
        assertEquals(2, gotW); assertEquals(0xFF010203.toInt(), gotPixels!![0])
        assertEquals("RFB 003.008\n", String(sent[0])); assertArrayEquals(byteArrayOf(2), sent[1])
        assertArrayEquals(RfbClient.encryptChallenge(challenge, "secret"), sent[2]); assertArrayEquals(byteArrayOf(1), sent[3])
        client.key(true, 0x61); assertArrayEquals(byteArrayOf(4, 1, 0, 0, 0, 0, 0, 0x61), sent.last())
        client.pointer(9, 9, 1); assertArrayEquals(byteArrayOf(5, 1, 0, 1, 0, 1), sent.last())  // clamped to the 2x2 framebuffer
        client.stop()
    }

    @Test fun authFailureIsReported() {
        val q = ByteQueue(); var err: String? = null; val latch = CountDownLatch(1)
        val c = RfbClient(q, {}, "x", object : RfbListener { override fun onConnected(name: String) {}; override fun onFrame(w: Int, h: Int, pixels: IntArray) {}
            override fun onError(msg: String) { err = msg; latch.countDown() } })
        q.push("RFB 003.008\n".toByteArray()); q.push(byteArrayOf(1, 2)); q.push(ByteArray(16)); q.push(RfbClient.u32(1)); q.push(RfbClient.u32(4) + "nope".toByteArray())
        c.start(); assertTrue(latch.await(5, TimeUnit.SECONDS)); assertEquals("nope", err)
    }
}
