package com.severcontrol.files

import com.severcontrol.backend.*
import com.severcontrol.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.sftp.FileMode
import java.io.InputStream
import java.io.OutputStream

interface FileBackend {
    val canWrite: Boolean
    suspend fun list(path: String): List<FileEntry>
    suspend fun download(path: String, out: OutputStream)
    suspend fun upload(dir: String, name: String, input: InputStream)
    suspend fun delete(path: String)
    suspend fun mkdir(path: String)
    suspend fun rename(path: String, newName: String)
}

/** Parent of an absolute path; "/" stays "/". */
fun parentPath(p: String): String { val t = p.trimEnd('/'); val i = t.lastIndexOf('/'); return if (i <= 0) "/" else t.substring(0, i) }

internal fun shq(s: String) = "'" + s.replace("'", "'\\''") + "'"
internal fun join(dir: String, name: String) = if (dir.endsWith("/")) dir + name else "$dir/$name"

/** One SSH connection to a node (or guest), used for SFTP and for `pct` commands. */
class SshConnection(private val host: String, private val user: String, private val password: String, private val verifier: net.schmizz.sshj.transport.verification.HostKeyVerifier) {
    init {
        java.security.Security.removeProvider("BC")
        java.security.Security.insertProviderAt(org.bouncycastle.jce.provider.BouncyCastleProvider(), 1)
    }

    suspend fun <T> use(block: (SSHClient) -> T): T = withContext(Dispatchers.IO) {
        SSHClient().use { ssh ->
            ssh.addHostKeyVerifier(verifier)
            ssh.connectTimeout = 5000
            ssh.connect(host)
            ssh.authPassword(user, password)
            block(ssh)
        }
    }
}

class SftpFiles(private val ssh: SshConnection) : FileBackend {
    override val canWrite = true
    override suspend fun list(path: String) = ssh.use { c ->
        c.newSFTPClient().use { s ->
            s.ls(path).filter { it.name != "." && it.name != ".." }
                .map { FileEntry(it.name, it.path, it.attributes.type == FileMode.Type.DIRECTORY, it.attributes.size, it.attributes.mtime * 1000L) }
                .sortedWith(compareByDescending<FileEntry> { it.isDir }.thenBy { it.name.lowercase() })
        }
    }
    override suspend fun download(path: String, out: OutputStream): Unit = ssh.use { c ->
        c.newSFTPClient().use { s -> s.open(path).use { f -> f.RemoteFileInputStream().use { it.copyTo(out) } } }
    }
    override suspend fun upload(dir: String, name: String, input: InputStream): Unit = ssh.use { c ->
        c.newSFTPClient().use { s ->
            s.open(join(dir, name), setOf(net.schmizz.sshj.sftp.OpenMode.WRITE, net.schmizz.sshj.sftp.OpenMode.CREAT, net.schmizz.sshj.sftp.OpenMode.TRUNC))
                .use { f -> f.RemoteFileOutputStream().use { input.copyTo(it) } }
        }
    }
    override suspend fun delete(path: String) = ssh.use { c ->
        c.newSFTPClient().use { s -> if (s.stat(path).type == FileMode.Type.DIRECTORY) s.rmdir(path) else s.rm(path) }
    }
    override suspend fun mkdir(path: String) = ssh.use { c -> c.newSFTPClient().use { it.mkdirs(path) } }
    override suspend fun rename(path: String, newName: String) = ssh.use { c -> c.newSFTPClient().use { it.rename(path, join(path.substringBeforeLast('/', "/").ifEmpty { "/" }, newName)) } }
}

/** LXC containers have no SFTP; everything goes through `pct exec` on the node. */
class LxcFiles(private val ssh: SshConnection, private val vmid: Int) : FileBackend {
    override val canWrite = true
    private fun pct(cmd: String) = "pct exec $vmid -- sh -c ${shq(cmd)}"

    private fun SSHClient.run(cmd: String): ByteArray = startSession().use { s ->
        val c = s.exec(cmd)
        val bytes = c.inputStream.readBytes()
        c.join(30, java.util.concurrent.TimeUnit.SECONDS)
        if ((c.exitStatus ?: 0) != 0) throw java.io.IOException("exit ${c.exitStatus}: ${String(c.errorStream.readBytes()).take(200)}")
        bytes
    }

    override suspend fun list(path: String) = ssh.use { c ->
        String(c.run(pct("ls -1Ap ${shq(path)}"))).lines().filter { it.isNotBlank() }.map {
            val dir = it.endsWith("/"); val n = it.trimEnd('/')
            FileEntry(n, join(path, n), dir)
        }.sortedWith(compareByDescending<FileEntry> { it.isDir }.thenBy { it.name.lowercase() })
    }
    override suspend fun download(path: String, out: OutputStream): Unit = ssh.use { c -> out.write(c.run(pct("cat ${shq(path)}"))) }
    override suspend fun upload(dir: String, name: String, input: InputStream): Unit = ssh.use { c ->
        val tmp = "/tmp/sc-upload-${System.nanoTime()}"
        c.newSFTPClient().use { s ->
            s.open(tmp, setOf(net.schmizz.sshj.sftp.OpenMode.WRITE, net.schmizz.sshj.sftp.OpenMode.CREAT)).use { f ->
                f.RemoteFileOutputStream().use { input.copyTo(it) }
            }
        }
        try { c.run("pct push $vmid ${shq(tmp)} ${shq(join(dir, name))}") } finally { c.run("rm -f ${shq(tmp)}") }
        Unit
    }
    override suspend fun delete(path: String) = ssh.use { c -> c.run(pct("rm -rf ${shq(path)}")); Unit }
    override suspend fun mkdir(path: String) = ssh.use { c -> c.run(pct("mkdir -p ${shq(path)}")); Unit }
    override suspend fun rename(path: String, newName: String) = ssh.use { c -> c.run(pct("mv ${shq(path)} ${shq(join(path.substringBeforeLast('/', "/").ifEmpty { "/" }, newName))}")); Unit }
}

/** Proxmox storage contents (ISOs, backups, templates) through the API; "/" lists storages. */
class PveStorageFiles(private val pve: PveBackend, private val node: String) : FileBackend {
    override val canWrite = false
    override suspend fun list(path: String): List<FileEntry> {
        val storage = path.trim('/').substringBefore('/')
        if (storage.isEmpty()) return pve.resources().filter { it.kind == "storage" && it.node == node }
            .map { FileEntry(it.name, "/${it.name}", true) }
        return pve.storageContent(node, storage).map {
            FileEntry(it.optString("volid").substringAfter(':'), "/$storage/${it.optString("volid")}", false, it.optLong("size"), it.optLong("ctime") * 1000)
        }
    }
    override suspend fun download(path: String, out: OutputStream) { throw UnsupportedOperationException("Use SFTP to download storage files") }
    override suspend fun upload(dir: String, name: String, input: InputStream) { throw UnsupportedOperationException() }
    override suspend fun delete(path: String) {
        val p = path.trim('/'); pve.deleteVolume(node, p.substringBefore('/'), p.substringAfter('/'))
    }
    override suspend fun mkdir(path: String) { throw UnsupportedOperationException() }
    override suspend fun rename(path: String, newName: String) { throw UnsupportedOperationException() }
}

class NasFiles(private val ls: suspend (String) -> List<FileEntry>) : FileBackend {
    override val canWrite = false
    override suspend fun list(path: String) = ls(path)
    override suspend fun download(path: String, out: OutputStream) { throw UnsupportedOperationException() }
    override suspend fun upload(dir: String, name: String, input: InputStream) { throw UnsupportedOperationException() }
    override suspend fun delete(path: String) { throw UnsupportedOperationException() }
    override suspend fun mkdir(path: String) { throw UnsupportedOperationException() }
    override suspend fun rename(path: String, newName: String) { throw UnsupportedOperationException() }
}
