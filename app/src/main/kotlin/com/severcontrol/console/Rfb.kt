package com.severcontrol.console

import java.io.IOException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/** Blocking byte pipe: websocket frames in, `readFully` out. */
class ByteQueue {
    private val q = LinkedBlockingQueue<ByteArray>()
    private var cur = ByteArray(0); private var pos = 0
    @Volatile private var closed = false
    private val END = ByteArray(0)
    fun push(b: ByteArray) { q.put(b) }
    fun close() { closed = true; q.put(END) }
    fun readFully(n: Int): ByteArray {
        val out = ByteArray(n); var got = 0
        while (got < n) {
            if (pos >= cur.size) {
                cur = q.poll(60, TimeUnit.SECONDS) ?: throw IOException("VNC server timed out")
                if (cur === END) { q.put(END); throw IOException("VNC connection closed") }
                pos = 0
            }
            val k = minOf(n - got, cur.size - pos); System.arraycopy(cur, pos, out, got, k); pos += k; got += k
        }
        return out
    }
    fun skip(n: Long) { var left = n; while (left > 0) { val k = minOf(left, 65536).toInt(); readFully(k); left -= k } }
}

interface RfbListener {
    fun onConnected(name: String)
    fun onFrame(w: Int, h: Int, pixels: IntArray)
    fun onError(msg: String)
}

/** Minimal RFB 3.8 client: VNC auth (or none), raw + CopyRect + DesktopSize, 32-bit true colour. */
class RfbClient(private val input: ByteQueue, private val out: (ByteArray) -> Unit, private val password: String, private val l: RfbListener) {
    private var w = 0; private var h = 0
    private var fb = IntArray(0)
    @Volatile private var running = true
    private var thread: Thread? = null

    fun start() { thread = Thread({ try { run() } catch (e: Exception) { if (running) l.onError(e.message ?: e.javaClass.simpleName) } }, "rfb").apply { isDaemon = true; start() } }
    fun stop() { running = false; thread?.interrupt(); input.close() }

    companion object {
        /** VNC auth: DES-ECB with the password's bytes bit-reversed as key. */
        fun encryptChallenge(challenge: ByteArray, password: String): ByteArray {
            val key = ByteArray(8)
            val pw = password.toByteArray(Charsets.ISO_8859_1)
            for (i in 0 until 8) { val b = if (i < pw.size) pw[i].toInt() and 0xff else 0; key[i] = (Integer.reverse(b) ushr 24).toByte() }
            val c = Cipher.getInstance("DES/ECB/NoPadding"); c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "DES"))
            return c.doFinal(challenge)
        }
        private fun be16(b: ByteArray, o: Int) = ((b[o].toInt() and 0xff) shl 8) or (b[o + 1].toInt() and 0xff)
        private fun be32(b: ByteArray, o: Int) = (be16(b, o) shl 16) or be16(b, o + 2)
        fun u16(v: Int) = byteArrayOf((v shr 8).toByte(), v.toByte())
        fun u32(v: Int) = byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())
    }

    private fun readString(): String { val n = be32(input.readFully(4), 0); return String(input.readFully(n)) }

    private fun run() {
        val ver = String(input.readFully(12))
        if (!ver.startsWith("RFB ")) throw IOException("Not a VNC server")
        val minor = ver.substring(8, 11).toIntOrNull() ?: 3
        out("RFB 003.00${if (minor >= 8) 8 else if (minor >= 7) 7 else 3}\n".toByteArray())
        val sec = if (minor >= 7) {
            val n = input.readFully(1)[0].toInt() and 0xff
            if (n == 0) throw IOException(readString())
            val types = input.readFully(n).map { it.toInt() and 0xff }
            val pick = if (2 in types) 2 else if (1 in types) 1 else throw IOException("No supported VNC security type: $types")
            out(byteArrayOf(pick.toByte())); pick
        } else be32(input.readFully(4), 0)
        if (sec == 2) {
            out(encryptChallenge(input.readFully(16), password))
        }
        if (sec == 2 || minor >= 8) {
            if (be32(input.readFully(4), 0) != 0) throw IOException(if (minor >= 8) readString() else "VNC authentication failed")
        }
        out(byteArrayOf(1))   // ClientInit: shared
        val init = input.readFully(24)
        w = be16(init, 0); h = be16(init, 2); fb = IntArray(w * h)
        val name = String(input.readFully(be32(init, 20)))
        // 32bpp, depth 24, little endian, true colour, 8 bits each, R<<16 G<<8 B
        out(byteArrayOf(0, 0, 0, 0, 32, 24, 0, 1, 0, -1, 0, -1, 0, -1, 16, 8, 0, 0, 0, 0))
        out(byteArrayOf(2, 0) + u16(3) + u32(0) + u32(1) + u32(-223))
        request(false)
        l.onConnected(name)
        while (running) {
            when (val t = input.readFully(1)[0].toInt() and 0xff) {
                0 -> update()
                1 -> { val hd = input.readFully(5); input.skip(be16(hd, 3) * 6L) }
                2 -> {}
                3 -> { input.readFully(3); input.skip(be32(input.readFully(4), 0).toLong()) }
                else -> throw IOException("Unknown VNC message $t")
            }
        }
    }

    private fun request(incremental: Boolean) =
        out(byteArrayOf(3, if (incremental) 1 else 0) + u16(0) + u16(0) + u16(w) + u16(h))

    private fun update() {
        val n = be16(input.readFully(3), 1)
        repeat(n) {
            val r = input.readFully(12)
            val x = be16(r, 0); val y = be16(r, 2); val rw = be16(r, 4); val rh = be16(r, 6); val enc = be32(r, 8)
            when (enc) {
                0 -> {
                    val data = input.readFully(rw * rh * 4)
                    for (row in 0 until rh) for (col in 0 until rw) {
                        val o = (row * rw + col) * 4
                        val px = (data[o].toInt() and 0xff) or ((data[o + 1].toInt() and 0xff) shl 8) or ((data[o + 2].toInt() and 0xff) shl 16)
                        val dx = x + col; val dy = y + row
                        if (dx < w && dy < h) fb[dy * w + dx] = px or (0xff shl 24)
                    }
                }
                1 -> {
                    val s = input.readFully(4); val sx = be16(s, 0); val sy = be16(s, 2)
                    val tmp = IntArray(rw * rh)
                    for (row in 0 until rh) for (col in 0 until rw) if (sx + col < w && sy + row < h) tmp[row * rw + col] = fb[(sy + row) * w + sx + col]
                    for (row in 0 until rh) for (col in 0 until rw) if (x + col < w && y + row < h) fb[(y + row) * w + x + col] = tmp[row * rw + col]
                }
                -223 -> { w = rw; h = rh; fb = IntArray(w * h) }
                else -> throw IOException("Unsupported VNC encoding $enc")
            }
        }
        l.onFrame(w, h, fb)
        request(true)
    }

    fun pointer(x: Int, y: Int, buttons: Int) = out(byteArrayOf(5, buttons.toByte()) + u16(x.coerceIn(0, maxOf(0, w - 1))) + u16(y.coerceIn(0, maxOf(0, h - 1))))
    fun key(down: Boolean, keysym: Int) = out(byteArrayOf(4, if (down) 1 else 0, 0, 0) + u32(keysym))
    fun typeText(s: String) { s.codePoints().forEach { cp -> val k = if (cp == 10) 0xFF0D else if (cp < 0x100) cp else 0x01000000 or cp; key(true, k); key(false, k) } }
    fun ctrlAltDel() { val ks = intArrayOf(0xFFE3, 0xFFE9, 0xFFFF); ks.forEach { key(true, it) }; ks.reversed().forEach { key(false, it) } }
}
