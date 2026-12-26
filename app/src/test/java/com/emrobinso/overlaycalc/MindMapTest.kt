package com.emrobinso.overlaycalc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class MindMapTest {
    private val sample = """<map version="1.0.1">
<!-- komentar -->
<node TEXT="Akar &amp; &#xe9;" ID="ID_1">
<node TEXT="Satu" POSITION="right" COLOR="#ff0000"><icon BUILTIN="idea"/><edge WIDTH="2"/>
<node TEXT="Anak"/></node>
<node POSITION="left"><richcontent TYPE="NODE"><html><body><p>Kaya</p></body></html></richcontent></node>
</node>
</map>"""

    @Test
    fun atributTidakDikenalTetapAda() {
        val out = MindMap.parse(sample).toXml()
        for (part in listOf("COLOR=\"#ff0000\"", "BUILTIN=\"idea\"", "WIDTH=\"2\"", "ID=\"ID_1\"", "<!-- komentar -->", "<richcontent")) {
            assertTrue(part, out.contains(part))
        }
        assertEquals("Akar & é", MindMap.parse(out).let { it.text(it.root) })
    }

    @Test
    fun teksDiLuarMapDiabaikan() {
        val m = MindMap.parse("Ini hasilnya:\n```xml\n$sample\n```\n")
        assertEquals(listOf("Satu", "Kaya"), m.children(m.root).map { m.text(it) })
    }

    @Test
    fun teksTidakValidDitolak() {
        for (bad in listOf("", "halo", "<map><node TEXT=\"a\">", "<map><node TEXT=\"a & b\"/></map>", "<map></map>",
            "<map><node TEXT=\"a\"/><node TEXT=\"b\"/></map>", "<map><!DOCTYPE x><node/></map>")) {
            assertThrows(bad, IllegalArgumentException::class.java) { MindMap.parse(bad) }
        }
    }

    @Test
    fun tambahUbahHapusLipat() {
        val m = MindMap.parse(sample)
        val added = m.addChild(m.root, "Tiga\nbaris \"dua\" <x>")
        assertEquals("right", added.getAttribute("POSITION"))
        val first = m.children(m.root)[0]
        m.toggleFold(first)
        assertTrue(m.isFolded(first))
        m.addChild(first, "buka")
        assertFalse(m.isFolded(first))
        assertFalse(m.remove(m.root))
        val back = MindMap.parse(m.toXml())
        assertEquals("Tiga\nbaris \"dua\" <x>", back.text(back.children(back.root)[2]))
        assertTrue(m.remove(added))
        assertEquals(2, m.children(m.root).size)
    }

    @Test
    fun tataLetakDuaSisiTanpaTumpang() {
        val m = MindMap.parse(
            "<map><node TEXT=\"r\">" + (1..6).joinToString("") { "<node TEXT=\"c$it\"><node TEXT=\"a\"/><node TEXT=\"b\"/></node>" } + "</node></map>"
        )
        val metrics = MindMetrics(10f, 2f, 2f, 20f, 4f, 100f)
        val boxes = MindLayout.layout(m, metrics) { it.length * 6f }
        assertEquals(19, boxes.size)
        assertTrue(boxes.any { it.side == 1 } && boxes.any { it.side == -1 })
        for (a in boxes) for (b in boxes) {
            if (a === b) continue
            val overlap = a.x < b.x + b.w && b.x < a.x + a.w && a.y < b.y + b.h && b.y < a.y + a.h
            assertFalse(overlap)
        }
        m.toggleFold(m.children(m.root)[0])
        assertEquals(17, MindLayout.layout(m, metrics) { it.length * 6f }.size)
    }

    @Test
    fun bungkusTeks() {
        assertEquals(listOf("aa bb", "cc"), MindLayout.wrap("aa bb cc", 30f) { it.length * 6f })
        assertEquals(listOf("abcde", "fg"), MindLayout.wrap("abcdefg", 30f) { it.length * 6f })
    }

    @Test
    fun penyimpananTidakMenimpa() {
        val dir: File = Files.createTempDirectory("mm").toFile()
        val store = MindStore(dir)
        val a = store.create("Ide/Baru", "x")
        val b = store.create("Ide/Baru", "y")
        assertEquals("Ide Baru", a)
        assertEquals("Ide Baru (2)", b)
        assertEquals("x", store.read(a))
        assertEquals("Lain", store.rename(a, "Lain"))
        store.delete(b)
        assertEquals(listOf("Lain"), store.list())
        dir.deleteRecursively()
    }
}
