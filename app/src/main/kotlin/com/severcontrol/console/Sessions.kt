package com.severcontrol.console

import com.severcontrol.backend.PveBackend
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString

/** Proxmox termproxy wire format. */
object TermProxyProtocol {
    fun handshake(user: String, ticket: String) = "$user:$ticket\n"
    fun input(data: String) = "0:${data.toByteArray().size}:$data"
    fun resize(cols: Int, rows: Int) = "1:$cols:$rows:"
    const val PING = "2"
    fun isOk(first: ByteArray) = first.size >= 2 && first[0] == 'O'.code.toByte() && first[1] == 'K'.code.toByte()
}

enum class ConsoleStatus { CONNECTING, CONNECTED, CLOSED, ERROR }

class TerminalSession(private val pve: PveBackend, val kind: String, val node: String, val vmid: Int?) {
    val status = MutableStateFlow(ConsoleStatus.CONNECTING)
    val error = MutableStateFlow<String?>(null)
    /** Bumped whenever the screen content changed, so the UI redraws. */
    val version = MutableStateFlow(0)
    @Volatile private var ws: WebSocket? = null
    @Volatile private var ready = false
    private var ping: Thread? = null
    val screen = TermScreen(80, 24) { send(it) }

    suspend fun connect() {
        status.value = ConsoleStatus.CONNECTING
        var info: PveBackend.ProxyInfo? = null
        val sent = java.util.concurrent.atomic.AtomicBoolean(false)
        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                info?.let { if (!sent.getAndSet(true)) webSocket.send(TermProxyProtocol.handshake(it.user, it.ticket)) }
            }
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                var b = bytes.toByteArray()
                if (!ready) {
                    if (!TermProxyProtocol.isOk(b)) { fail("Console refused the connection"); return }
                    ready = true; status.value = ConsoleStatus.CONNECTED
                    webSocket.send(TermProxyProtocol.resize(screen.cols, screen.rows))
                    b = b.copyOfRange(2, b.size)
                }
                screen.feed(b); version.value++
            }
            override fun onMessage(webSocket: WebSocket, text: String) = onMessage(webSocket, text.encodeToByteArray().toByteString())
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = fail(t.message ?: "connection lost")
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { status.value = ConsoleStatus.CLOSED }
        }
        // `info` is read in onOpen, which can only run after openConsole has returned it.
        val (sock, i) = pve.openConsole(kind, node, vmid, listener)
        info = i; ws = sock
        if (!sent.getAndSet(true)) sock.send(TermProxyProtocol.handshake(i.user, i.ticket))   // onOpen may have fired before `info` was set
        ping = Thread { try { while (true) { Thread.sleep(30_000); ws?.send(TermProxyProtocol.PING) ?: break } } catch (_: InterruptedException) {} }.apply { isDaemon = true; start() }
    }

    private fun fail(msg: String) { error.value = msg; status.value = ConsoleStatus.ERROR }

    fun send(s: String) { if (ready) ws?.send(TermProxyProtocol.input(s)) }

    fun resize(cols: Int, rows: Int) {
        if (cols < 2 || rows < 2 || (cols == screen.cols && rows == screen.rows)) return
        screen.resize(cols, rows); version.value++
        if (ready) ws?.send(TermProxyProtocol.resize(cols, rows))
    }

    fun close() { ping?.interrupt(); ws?.close(1000, null); ws = null; status.value = ConsoleStatus.CLOSED }
}

class VncSession(private val pve: PveBackend, val node: String, val vmid: Int) {
    val status = MutableStateFlow(ConsoleStatus.CONNECTING)
    val error = MutableStateFlow<String?>(null)
    val frame = MutableStateFlow<Frame?>(null)
    class Frame(val w: Int, val h: Int, val pixels: IntArray, val seq: Int)
    private var rfb: RfbClient? = null
    @Volatile private var ws: WebSocket? = null
    private var seq = 0

    suspend fun connect() {
        status.value = ConsoleStatus.CONNECTING
        val queue = ByteQueue()
        val listener = object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) { queue.push(bytes.toByteArray()) }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { queue.close(); fail(t.message ?: "connection lost") }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { queue.close(); status.value = ConsoleStatus.CLOSED }
        }
        val (sock, info) = pve.openConsole("vnc", node, vmid, listener)
        ws = sock
        rfb = RfbClient(queue, { sock.send(it.toByteString()) }, info.password, object : RfbListener {
            override fun onConnected(name: String) { status.value = ConsoleStatus.CONNECTED }
            override fun onFrame(w: Int, h: Int, pixels: IntArray) { frame.value = Frame(w, h, pixels.copyOf(), ++seq) }
            override fun onError(msg: String) = fail(msg)
        }).also { it.start() }
    }

    private fun fail(msg: String) { error.value = msg; status.value = ConsoleStatus.ERROR }
    fun pointer(x: Int, y: Int, buttons: Int) { rfb?.pointer(x, y, buttons) }
    fun key(down: Boolean, keysym: Int) { rfb?.key(down, keysym) }
    fun type(text: String) { rfb?.typeText(text) }
    fun ctrlAltDel() { rfb?.ctrlAltDel() }
    fun close() { rfb?.stop(); ws?.close(1000, null); ws = null; status.value = ConsoleStatus.CLOSED }
}
