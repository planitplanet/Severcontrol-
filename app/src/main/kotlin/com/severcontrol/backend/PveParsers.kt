package com.severcontrol.backend

import org.json.JSONArray
import org.json.JSONObject

data class Snapshot(val name: String, val description: String, val time: Long, val parent: String, val vmstate: Boolean)
data class RrdPoint(val time: Long, val cpu: Double, val mem: Double, val maxMem: Double, val netIn: Double, val netOut: Double, val diskRead: Double, val diskWrite: Double)
data class Backup(val volid: String, val storage: String, val size: Long, val time: Long, val format: String, val notes: String)

private fun JSONArray.objs() = (0 until length()).map { getJSONObject(it) }

data class ServiceInfo(val id: String, val name: String, val description: String, val state: String)

object PveParsers {
    /** Task log and syslog both come as [{n: lineNo, t: text}]. */
    fun logLines(a: JSONArray) = a.objs().sortedBy { it.optInt("n") }.map { it.optString("t") }

    fun services(a: JSONArray) = a.objs().map { ServiceInfo(it.optString("service"), it.optString("name", it.optString("service")), it.optString("desc"), it.optString("state")) }
        .sortedBy { it.id }

    /** vzdump-qemu-100-... or vzdump-lxc-101-... -> "qemu"/"lxc"; null for anything else. */
    fun backupKind(volid: String): String? = Regex("vzdump-(qemu|lxc)-").find(volid.substringAfter(':'))?.groupValues?.get(1)
    fun backupVmid(volid: String): Int? = Regex("vzdump-(?:qemu|lxc)-(\\d+)-").find(volid)?.groupValues?.get(1)?.toIntOrNull()

    /** "current" is Proxmox's pseudo-entry for the running state, not a snapshot. */
    fun snapshots(a: JSONArray) = a.objs().filter { it.optString("name") != "current" }.map {
        Snapshot(it.getString("name"), it.optString("description"), it.optLong("snaptime"), it.optString("parent"), it.optInt("vmstate") == 1)
    }.sortedBy { it.time }

    /** rrddata rows may omit fields (null) for gaps; those become NaN so charts can skip them. */
    fun rrd(a: JSONArray) = a.objs().map {
        fun d(k: String) = if (it.isNull(k) || !it.has(k)) Double.NaN else it.optDouble(k, Double.NaN)
        RrdPoint(it.optLong("time"), d("cpu"), d("mem"), d("maxmem"), d("netin"), d("netout"), d("diskread"), d("diskwrite"))
    }

    fun backups(a: JSONArray, storage: String) = a.objs().filter { it.optString("content") == "backup" }.map {
        Backup(it.getString("volid"), storage, it.optLong("size"), it.optLong("ctime"), it.optString("format"), it.optString("notes"))
    }.sortedByDescending { it.time }

    fun config(o: JSONObject): List<Pair<String, String>> =
        o.keys().asSequence().sorted().map { it to o.opt(it).toString() }.toList()
}
