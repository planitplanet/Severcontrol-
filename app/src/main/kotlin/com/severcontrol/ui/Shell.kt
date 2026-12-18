package com.severcontrol.ui

import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import com.severcontrol.console.*

private val Palette = intArrayOf(
    0x000000, 0xcd3131, 0x0dbc79, 0xe5e510, 0x2472c8, 0xbc3fbc, 0x11a8cd, 0xe5e5e5,
    0x666666, 0xf14c4c, 0x23d18b, 0xf5f543, 0x3b8eea, 0xd670d6, 0x29b8db, 0xffffff)

private const val OPAQUE = 0xFF000000.toInt()
private fun cube(x: Int) = if (x == 0) 0 else 55 + x * 40

fun xtermColor(c: Int, default: Int): Int {
    if (c == TermScreen.DEFAULT) return default
    if (c and TermScreen.RGB != 0) return OPAQUE or (c and 0xFFFFFF)
    if (c < 16) return OPAQUE or Palette[c]
    if (c < 232) { val i = c - 16; return OPAQUE or (cube(i / 36) shl 16) or (cube(i / 6 % 6) shl 8) or cube(i % 6) }
    val g = 8 + (c - 232) * 10
    return OPAQUE or (g shl 16) or (g shl 8) or g
}

/** Maps typed text plus the Ctrl toggle to the bytes a terminal expects. */
fun ctrlify(s: String): String = if (s.length == 1 && s[0].lowercaseChar() in 'a'..'z') (s[0].lowercaseChar() - 'a' + 1).toChar().toString() else if (s == "[") "\u001b" else s

@Composable
fun ShellScreen(vm: AppViewModel) {
    val res by vm.resources.collectAsState()
    val term by vm.term.collectAsState()
    val vnc by vm.vnc.collectAsState()
    var menu by remember { mutableStateOf(false) }
    val isPve = vm.active?.type == com.severcontrol.data.ServerType.PROXMOX
    val ctx = androidx.compose.ui.platform.LocalContext.current
    // Android 13+ needs this for the "console open" notification; denying it still lets consoles work.
    val notifPerm = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { }
    fun ensureNotif() { if (android.os.Build.VERSION.SDK_INT >= 33 && androidx.core.content.ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) notifPerm.launch(android.Manifest.permission.POST_NOTIFICATIONS) }
    Column(Modifier.fillMaxSize()) {
        if (!isPve) { Text("Console is available for Proxmox VE servers.", Modifier.padding(16.dp)); return }
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton({ menu = true }) { Icon(Icons.Default.Terminal, null); Spacer(Modifier.width(6.dp)); Text("Connect to…") }
            DropdownMenu(menu, { menu = false }) {
                res.filter { it.kind == "node" }.forEach { n -> DropdownMenuItem({ Text("Node ${n.name} (shell)") }, { menu = false; ensureNotif(); vm.openTerminal("node", n.name, null) }) }
                res.filter { it.kind == "lxc" && it.running }.forEach { c -> DropdownMenuItem({ Text("CT ${c.vmid} ${c.name} (shell)") }, { menu = false; ensureNotif(); vm.openTerminal("lxc", c.node, c.vmid) }) }
                res.filter { it.kind == "qemu" && it.running }.forEach { v ->
                    DropdownMenuItem({ Text("VM ${v.vmid} ${v.name} (screen)") }, { menu = false; ensureNotif(); vm.openVnc(v.node, v.vmid ?: 0) })
                    DropdownMenuItem({ Text("VM ${v.vmid} ${v.name} (serial, needs serial0)") }, { menu = false; ensureNotif(); vm.openTerminal("qemu", v.node, v.vmid) })
                }
            }
            Spacer(Modifier.weight(1f))
            if (term != null || vnc != null) IconButton(vm::closeConsole) { Icon(Icons.Default.Close, "Disconnect") }
        }
        when {
            term != null -> TerminalPane(term!!, vm, rememberLayoutInfo())
            vnc != null -> VncPane(vnc!!, vm)
            else -> Text("Pick a node, container or VM. Containers and nodes open a text shell; VMs open their screen over VNC.", Modifier.padding(16.dp))
        }
    }
}

@Composable
private fun StatusLine(status: ConsoleStatus, err: String?, onReconnect: () -> Unit) {
    when (status) {
        ConsoleStatus.CONNECTING -> LinearProgressIndicator(Modifier.fillMaxWidth())
        ConsoleStatus.ERROR -> Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) { Text(err ?: "Connection error", color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f)); TextButton(onReconnect) { Text("Reconnect") } }
        ConsoleStatus.CLOSED -> Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) { Text("Disconnected", Modifier.weight(1f)); TextButton(onReconnect) { Text("Reconnect") } }
        else -> {}
    }
}

@Composable
fun TerminalPane(t: TerminalSession, vm: AppViewModel, layout: LayoutInfo) {
    val frac = if (layout.tabletop) layout.hingeTopFraction else null
    val quick by vm.quick.collectAsState()
    var quickMenu by remember { mutableStateOf(false) }
    var quickEdit by remember { mutableStateOf(false) }
    val status by t.status.collectAsState(); val err by t.error.collectAsState(); val ver by t.version.collectAsState()
    var ctrl by remember { mutableStateOf(false) }
    var scroll by remember { mutableIntStateOf(0) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val textSize = with(LocalDensity.current) { 13.dp.toPx() }
    val paint = remember(textSize) { Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.MONOSPACE; this.textSize = textSize } }
    val cw = paint.measureText("M"); val fm = paint.fontMetrics; val ch = fm.descent - fm.ascent
    LaunchedEffect(size, cw) { if (size.width > 0) t.resize((size.width / cw).toInt(), (size.height / ch).toInt()) }
    fun send(s: String) { scroll = 0; t.send(if (ctrl) ctrlify(s).also { ctrl = false } else s) }
    val cursorKeys = t.screen.appCursorKeys
    fun arrow(c: Char) = if (cursorKeys) "\u001bO$c" else "\u001b[$c"
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }

    Column(Modifier.fillMaxSize()) {
        if (quickEdit) QuickEditor(vm) { quickEdit = false }
        StatusLine(status, err, vm::reconnectConsole)
        Box(Modifier.weight(frac ?: 1f).fillMaxWidth().background(Color.Black).onSizeChanged { size = it }.clipToBounds()
            .pointerInput(Unit) { detectDragGestures { _, d -> scroll = (scroll + (d.y / ch).toInt().let { if (it == 0) (if (d.y > 0) 1 else -1) else it }).coerceIn(0, t.screen.scrollback.size) } }
            .pointerInput(Unit) { detectTapGestures { focus.requestFocus() } }) {
            Canvas(Modifier.fillMaxSize()) {
                @Suppress("UNUSED_EXPRESSION") ver
                val s = t.screen
                synchronized(s) {
                    val sb = s.scrollback; val total = sb.size + s.rows
                    val firstVisible = (total - s.rows - scroll).coerceAtLeast(0)
                    drawIntoCanvas { c ->
                        val cv = c.nativeCanvas; val bgp = Paint()
                        for (r in 0 until s.rows) {
                            val idx = firstVisible + r
                            val line = if (idx < sb.size) sb[idx] else if (idx - sb.size < s.rows) s.line(idx - sb.size) else continue
                            val y = r * ch; var col = 0
                            while (col < minOf(line.cols, s.cols)) {
                                var e = col
                                while (e + 1 < minOf(line.cols, s.cols) && line.fg[e + 1] == line.fg[col] && line.bg[e + 1] == line.bg[col] && line.fl[e + 1] == line.fl[col]) e++
                                var fgc = xtermColor(line.fg[col].let { if (it in 0..7 && line.fl[col] and TermScreen.BOLD != 0) it + 8 else it }, 0xFFE5E5E5.toInt()); var bgc = xtermColor(line.bg[col], 0xFF000000.toInt())
                                if (line.fl[col] and TermScreen.INVERSE != 0) { val tmp = fgc; fgc = bgc; bgc = tmp }
                                if (bgc != 0xFF000000.toInt()) { bgp.color = bgc; cv.drawRect(col * cw, y, (e + 1) * cw, y + ch, bgp) }
                                paint.color = fgc; paint.isFakeBoldText = line.fl[col] and TermScreen.BOLD != 0
                                val str = buildString { for (i in col..e) appendCodePoint(line.ch[i]) }
                                if (str.isNotBlank()) cv.drawText(str, col * cw, y - fm.ascent, paint)
                                col = e + 1
                            }
                            if (scroll == 0 && r == s.cy && s.cursorVisible) { bgp.color = 0x99FFFFFF.toInt(); cv.drawRect(s.cx * cw, y, (s.cx + 1) * cw, y + ch, bgp) }
                        }
                    }
                }
            }
        }
        Column(if (frac != null) Modifier.weight(1f - frac) else Modifier) {
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp)) {
            Box {
                AssistChip({ quickMenu = true }, { Text("Quick") }, leadingIcon = { Icon(Icons.Default.Bolt, null) })
                DropdownMenu(quickMenu, { quickMenu = false }) {
                    quick.forEach { q -> DropdownMenuItem({ Column { Text(q.name); Text(q.command, style = MaterialTheme.typography.labelSmall) } }, { quickMenu = false; send(q.command + "\r") }) }
                    HorizontalDivider(); DropdownMenuItem({ Text("Edit list…") }, { quickMenu = false; quickEdit = true })
                }
            }
            Spacer(Modifier.width(4.dp))
            FilterChip(ctrl, { ctrl = !ctrl }, { Text("Ctrl") })
            Spacer(Modifier.width(4.dp))
            listOf("Esc" to "\u001b", "Tab" to "\t", "↑" to arrow('A'), "↓" to arrow('B'), "←" to arrow('D'), "→" to arrow('C'),
                "Home" to "\u001b[H", "End" to "\u001b[F", "PgUp" to "\u001b[5~", "PgDn" to "\u001b[6~", "^C" to "\u0003", "^D" to "\u0004", "|" to "|", "~" to "~", "/" to "/", "-" to "-").forEach { (l, v) ->
                TextButton({ send(v) }, contentPadding = PaddingValues(horizontal = 8.dp)) { Text(l) }
            }
        }
        var text by remember { mutableStateOf("") }
        OutlinedTextField(text, { n ->
            if (n.length > text.length) send(n.substring(text.length)) else repeat(text.length - n.length) { send("\u007f") }
            text = n.takeLast(32)
        }, Modifier.fillMaxWidth().padding(horizontal = 8.dp).focusRequesterCompat(focus).onPreviewKeyEvent { e ->
            if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
            val seq = when (e.key) {
                Key.Enter -> "\r"; Key.Tab -> "\t"; Key.Escape -> "\u001b"; Key.DirectionUp -> arrow('A'); Key.DirectionDown -> arrow('B')
                Key.DirectionLeft -> arrow('D'); Key.DirectionRight -> arrow('C'); Key.Delete -> "\u001b[3~"
                else -> if (e.isCtrlPressed && e.key.keyCode in Key.A.keyCode..Key.Z.keyCode) ((e.key.keyCode - Key.A.keyCode) + 1).toInt().toChar().toString() else null
            }
            if (seq != null) { send(seq); true } else false
        }, singleLine = true, placeholder = { Text("Type here, Enter to send") },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send, autoCorrectEnabled = false),
            keyboardActions = KeyboardActions(onSend = { send("\r"); text = "" }))
        }
    }
}

private fun Modifier.focusRequesterCompat(f: androidx.compose.ui.focus.FocusRequester) = this.then(Modifier.focusRequester(f))

@Composable
fun VncPane(v: VncSession, vm: AppViewModel) {
    val status by v.status.collectAsState(); val err by v.error.collectAsState(); val frame by v.frame.collectAsState()
    var bmp by remember { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(frame?.seq) {
        frame?.let { f ->
            val b = bmp?.takeIf { it.width == f.w && it.height == f.h } ?: Bitmap.createBitmap(f.w, f.h, Bitmap.Config.ARGB_8888)
            b.setPixels(f.pixels, 0, f.w, 0, 0, f.w, f.h); bmp = b
        }
    }
    var box by remember { mutableStateOf(IntSize.Zero) }
    var text by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize()) {
        StatusLine(status, err, vm::reconnectConsole)
        Box(Modifier.weight(1f).fillMaxWidth().background(Color.Black).onSizeChanged { box = it }, contentAlignment = Alignment.Center) {
            bmp?.let { b ->
                val scale = minOf(box.width.toFloat() / b.width, box.height.toFloat() / b.height)
                val dw = b.width * scale; val dh = b.height * scale
                fun map(o: Offset) = ((o.x - (box.width - dw) / 2) / scale).toInt() to ((o.y - (box.height - dh) / 2) / scale).toInt()
                Image(b.asImageBitmap(), "VM screen", Modifier.fillMaxSize()
                    .pointerInput(b.width, box) { detectTapGestures(onTap = { o -> val (x, y) = map(o); v.pointer(x, y, 0); v.pointer(x, y, 1); v.pointer(x, y, 0) },
                        onLongPress = { o -> val (x, y) = map(o); v.pointer(x, y, 0); v.pointer(x, y, 4); v.pointer(x, y, 0) },
                        onDoubleTap = { o -> val (x, y) = map(o); repeat(2) { v.pointer(x, y, 1); v.pointer(x, y, 0) } }) }
                    .pointerInput(b.width, box) { detectDragGestures(onDragStart = { o -> val (x, y) = map(o); v.pointer(x, y, 1) },
                        onDragEnd = { }, onDrag = { c, _ -> val (x, y) = map(c.position); v.pointer(x, y, 1) }) })
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp)) {
            listOf("Esc" to 0xFF1B, "Tab" to 0xFF09, "↑" to 0xFF52, "↓" to 0xFF54, "←" to 0xFF51, "→" to 0xFF53, "Enter" to 0xFF0D, "Bksp" to 0xFF08, "Del" to 0xFFFF).forEach { (l, k) ->
                TextButton({ v.key(true, k); v.key(false, k) }, contentPadding = PaddingValues(horizontal = 8.dp)) { Text(l) }
            }
            TextButton({ v.ctrlAltDel() }) { Text("Ctrl+Alt+Del") }
        }
        OutlinedTextField(text, { n -> if (n.length > text.length) v.type(n.substring(text.length)) else repeat(text.length - n.length) { v.key(true, 0xFF08); v.key(false, 0xFF08) }; text = n.takeLast(32) },
            Modifier.fillMaxWidth().padding(horizontal = 8.dp), singleLine = true, placeholder = { Text("Type to the VM") },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send, autoCorrectEnabled = false),
            keyboardActions = KeyboardActions(onSend = { v.key(true, 0xFF0D); v.key(false, 0xFF0D); text = "" }))
    }
}

@Composable
private fun QuickEditor(vm: AppViewModel, onClose: () -> Unit) {
    val quick by vm.quick.collectAsState()
    var name by remember { mutableStateOf("") }; var cmd by remember { mutableStateOf("") }
    AlertDialog(onClose, title = { Text("Quick commands") }, text = { Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        quick.forEach { q -> Row(verticalAlignment = Alignment.CenterVertically) { Column(Modifier.weight(1f)) { Text(q.name); Text(q.command, style = MaterialTheme.typography.labelSmall) }
            IconButton({ vm.deleteQuick(q) }) { Icon(Icons.Default.Delete, "Delete") } } }
        OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true); OutlinedTextField(cmd, { cmd = it }, label = { Text("Command") }, singleLine = true)
        TextButton({ vm.addQuick(name, cmd); name = ""; cmd = "" }, enabled = name.isNotBlank() && cmd.isNotBlank()) { Text("Add") } } },
        confirmButton = { TextButton(onClose) { Text("Done") } })
}
