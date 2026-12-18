package com.severcontrol

import androidx.compose.ui.graphics.Color
import com.severcontrol.backend.PveParsers
import com.severcontrol.ui.ChartSeries
import com.severcontrol.ui.chartRange
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class GuestTest {
    @Test fun snapshotsDropCurrentAndSortByTime() {
        val a = JSONArray("""[{"name":"b","snaptime":20,"parent":"a","description":"x","vmstate":1},{"name":"current","parent":"b"},{"name":"a","snaptime":10}]""")
        val s = PveParsers.snapshots(a); assertEquals(listOf("a", "b"), s.map { it.name }); assertTrue(s[1].vmstate); assertEquals("a", s[1].parent)
    }
    @Test fun rrdKeepsGapsAsNaN() {
        val p = PveParsers.rrd(JSONArray("""[{"time":1,"cpu":0.5,"mem":100,"maxmem":200},{"time":2}]"""))
        assertEquals(0.5, p[0].cpu, 0.0); assertTrue(p[1].cpu.isNaN()); assertTrue(p[0].netIn.isNaN())
    }
    @Test fun backupsFilterAndSort() {
        val a = JSONArray("""[{"volid":"s:backup/a","content":"backup","size":5,"ctime":1,"format":"pbs-ct"},{"volid":"s:iso/x","content":"iso"},{"volid":"s:backup/b","content":"backup","ctime":9}]""")
        assertEquals(listOf("s:backup/b", "s:backup/a"), PveParsers.backups(a, "s").map { it.volid })
    }
    @Test fun configIsSorted() { assertEquals(listOf("a", "b"), PveParsers.config(JSONObject("""{"b":1,"a":"x"}""")).map { it.first }) }
    @Test fun chartRangeHandlesGapsAndEmpty() {
        assertEquals(0.0 to 1.0, chartRange(listOf(ChartSeries("x", Color.Red, listOf(Double.NaN)))))
        assertEquals(0.0 to 7.0, chartRange(listOf(ChartSeries("x", Color.Red, listOf(3.0, Double.NaN, 7.0)))))
    }
}

class FilePathTest {
    @Test fun parentPaths() {
        assertEquals("/", com.severcontrol.files.parentPath("/")); assertEquals("/", com.severcontrol.files.parentPath("/etc"))
        assertEquals("/etc", com.severcontrol.files.parentPath("/etc/hosts")); assertEquals("/etc", com.severcontrol.files.parentPath("/etc/ssh/"))
    }
}

class AddonManifestFileTest {
    @Test fun exampleAddonManifestIsValid() {
        val f = java.io.File("../examples/hello-addon/manifest.json")
        val m = com.severcontrol.addons.AddonManifest.parse(f.readText())
        assertEquals("hello-addon", m.id); assertEquals(listOf("resources"), m.permissions)
    }
}

class OpsParsersTest {
    @Test fun logLinesAreOrdered() { assertEquals(listOf("a", "b"), PveParsers.logLines(JSONArray("""[{"n":2,"t":"b"},{"n":1,"t":"a"}]"""))) }
    @Test fun servicesSorted() { val s = PveParsers.services(JSONArray("""[{"service":"b","name":"B","state":"running"},{"service":"a","state":"stopped","desc":"d"}]""")); assertEquals(listOf("a", "b"), s.map { it.id }); assertEquals("a", s[0].name) }
    @Test fun backupKindAndId() {
        assertEquals("qemu", PveParsers.backupKind("local:backup/vzdump-qemu-100-2026_01_01-00_00_00.vma.zst"))
        assertEquals("lxc", PveParsers.backupKind("local:backup/vzdump-lxc-101-2026_01_01-00_00_00.tar.zst"))
        assertNull(PveParsers.backupKind("local:iso/debian.iso"))
        assertEquals(101, PveParsers.backupVmid("local:backup/vzdump-lxc-101-2026_01_01-00_00_00.tar.zst"))
    }
}

class QuickCommandTest {
    @Test fun roundTripAndDefaults() {
        val l = listOf(com.severcontrol.data.QuickCommand("a", "echo \"hi\" | cat"))
        assertEquals(l, com.severcontrol.data.QuickCommandCodec.decode(com.severcontrol.data.QuickCommandCodec.encode(l)))
        assertEquals(com.severcontrol.data.QuickCommandCodec.defaults, com.severcontrol.data.QuickCommandCodec.decode(null))
        assertEquals(com.severcontrol.data.QuickCommandCodec.defaults, com.severcontrol.data.QuickCommandCodec.decode("not json"))
    }
}

class AdaptiveTest {
    @Test fun wideRules() {
        assertFalse(com.severcontrol.ui.Adaptive.isWide(411, false)); assertTrue(com.severcontrol.ui.Adaptive.isWide(600, false)); assertTrue(com.severcontrol.ui.Adaptive.isWide(400, true))
    }
    @Test fun hingeSplit() {
        assertEquals(500f to 500f, com.severcontrol.ui.Adaptive.split(1040f, 500f, 540f)); assertNull(com.severcontrol.ui.Adaptive.split(1000f, null, null)); assertNull(com.severcontrol.ui.Adaptive.split(1000f, 600f, 500f))
    }
}

class TabletopTest {
    @Test fun fractionClampedAndValidated() {
        assertEquals(0.5f, com.severcontrol.ui.Adaptive.tabletopFraction(400f, 800f)!!, 0.001f)
        assertEquals(0.25f, com.severcontrol.ui.Adaptive.tabletopFraction(50f, 800f)!!, 0.001f)
        assertNull(com.severcontrol.ui.Adaptive.tabletopFraction(0f, 800f)); assertNull(com.severcontrol.ui.Adaptive.tabletopFraction(900f, 800f))
    }
}
