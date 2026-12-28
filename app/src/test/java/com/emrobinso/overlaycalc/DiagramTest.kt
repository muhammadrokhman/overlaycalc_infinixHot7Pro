package com.emrobinso.overlaycalc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagramTest {
    private val metrics = DiagramMetrics(1f, 16f) { it.length * 7f }

    private fun boxes(d: Diagram, folded: Set<String> = emptySet()) =
        d.scene(metrics, folded).shapes.filterIsInstance<BoxShape>()

    private fun error(source: String): String = try {
        Diagrams.parse(source)
        ""
    } catch (e: IllegalArgumentException) {
        e.message ?: ""
    }

    private fun overlap(a: BoxShape, b: BoxShape) =
        a.x < b.x + b.w && b.x < a.x + a.w && a.y < b.y + b.h && b.y < a.y + a.h

    private fun noOverlap(list: List<BoxShape>) {
        for (i in list.indices) for (j in i + 1 until list.size) {
            assertTrue("${list[i].lines} menimpa ${list[j].lines}", !overlap(list[i], list[j]))
        }
    }

    @Test
    fun jsonTreeAndFold() {
        val d = Diagrams.parse("""{"a": 1.50, "b": [true, null, "x\ny"], "c": {}}""")
        assertEquals("JSON", d.kind)
        val labels = boxes(d).map { it.lines.joinToString(" ") }
        assertTrue(labels.containsAll(listOf("a: 1.50", "b [3]", "0: true", "1: null", "c {}")))
        noOverlap(boxes(d))
        assertEquals(4, boxes(d, setOf("0.1")).size)
    }

    @Test
    fun yamlStructures() {
        val y = """
            # komentar
            nama: Toko   # akhir
            url: "http://x.y/#a"
            daftar:
            - id: 1
              tag: [a, "b, c", {k: v}]
            -   - dalam
            -
              z: ~
            teks: |
              baris satu
              baris dua
            kosong:
        """.trimIndent()
        val d = Diagrams.parse(y) as DataTree
        assertEquals("YAML", d.kind)
        assertEquals(listOf("nama: Toko", "url: http://x.y/#a", "daftar [3]", "teks: baris satu\nbaris dua", "kosong: null"), d.root.children.map { it.label })
        val list = d.root.children[2].children
        assertEquals("tag [3]", list[0].children[1].label)
        assertEquals("1: b, c", list[0].children[1].children[1].label)
        assertEquals("0: dalam", list[1].children[0].label)
        assertEquals("z: null", list[2].children[0].label)
    }

    @Test
    fun dataErrors() {
        assertTrue(error("{\"a\":1,}").startsWith("JSON tidak valid"))
        assertTrue(error("{\"a\":1} x").contains("berlebih"))
        assertTrue(error("a: 1\na: 2").contains("kunci ganda"))
        assertTrue(error("a: *x").contains("alias"))
        assertTrue(error("a:\n  b: 1\n c: 2").contains("baris 3"))
        assertTrue(error("halo dunia").contains("Tidak dikenali"))
        assertTrue(error("flowchart TD\n A-->B").contains("belum didukung"))
        assertTrue(error("[".repeat(500)).isNotEmpty())
        assertTrue(error("a: " + "[".repeat(500) + "]".repeat(500)).isNotEmpty())
        assertTrue(error("  ").contains("kosong"))
    }

    @Test
    fun gitGraph() {
        val g = Diagrams.parse(
            """
            Ini hasilnya:
            ```mermaid
            gitGraph
               commit id: "awal"
               branch develop order: 2
               commit tag: "v1: rc"
               branch fitur
               commit type: HIGHLIGHT
               checkout main
               commit
               merge develop tag: "v2"
               cherry-pick id: "c2"
            ```
            """.trimIndent()
        ) as GitGraph
        assertEquals(listOf("main", "fitur", "develop"), g.branches)
        assertEquals(6, g.commits.size)
        assertEquals("v1: rc", g.commits[1].tag)
        assertTrue(g.commits[4].merge)
        assertEquals("develop", g.commits[4].parents[1].branch)
        assertTrue(g.commits[5].picked && !g.commits[5].merge)
        assertTrue(g.scene(metrics).shapes.isNotEmpty())
        assertTrue((Diagrams.parse("gitGraph TB:\n commit") as GitGraph).vertical)
    }

    @Test
    fun gitErrors() {
        assertTrue(error("gitGraph\n checkout x").contains("baris 2"))
        assertTrue(error("gitGraph\n commit\n merge main").contains("dirinya"))
        assertTrue(error("gitGraph\n commit id: \"a\"\n commit id: \"a\"").contains("sudah dipakai"))
        assertTrue(error("gitGraph\n commit\n branch d\n checkout main\n merge d").contains("sama"))
        assertTrue(error("gitGraph\n commit\n cherry-pick id: \"q\"").contains("tidak ada"))
        assertTrue(error("gitGraph").contains("belum punya commit"))
    }

    @Test
    fun stateDiagram() {
        val s = Diagrams.parse(
            """
            stateDiagram-v2
              %% komentar
              [*] --> Diam
              Diam --> Jalan : mulai
              Jalan --> Diam : henti
              Jalan --> Jalan : ulang
              state "Sedang jalan" as Jalan
              state pilih <<choice>>
              Jalan --> pilih
              state Proses {
                [*] --> satu
                satu --> [*]
                --
                [*] --> dua
              }
              pilih --> Proses
              Proses --> [*]
              note right of Diam : menunggu
              note left of Proses
                baris 1
                baris 2
              end note
            """.trimIndent()
        ) as StateDiagram
        val proses = s.root.children.first { it.id == "Proses" }
        assertEquals(2, proses.children.size)
        assertTrue(proses.children.all { it.type == StateDiagram.Type.REGION })
        assertEquals("Sedang jalan", s.root.children.first { it.id == "Jalan" }.title)
        assertEquals(StateDiagram.Type.CHOICE, s.root.children.first { it.id == "pilih" }.type)
        val scene = s.scene(metrics)
        noOverlap(boxes(s).filter { it.fill == Fill.NODE })
        val group = boxes(s).first { it.fill == Fill.GROUP }
        for (inner in boxes(s).filter { it.lines == listOf("satu") || it.lines == listOf("dua") }) {
            assertTrue(inner.x >= group.x && inner.y >= group.y && inner.x + inner.w <= group.x + group.w && inner.y + inner.h <= group.y + group.h)
        }
        assertEquals(s.edges.size, scene.shapes.filterIsInstance<LineShape>().count { it.arrow })
    }

    @Test
    fun stateDirectionAndErrors() {
        assertTrue((Diagrams.parse("stateDiagram\n direction LR\n a-->b-2:::x : t") as StateDiagram).horizontal)
        assertTrue(error("stateDiagram-v2\n state A {\n b").contains("belum ditutup"))
        assertTrue(error("stateDiagram-v2\n }").contains("tanpa pasangan"))
        assertTrue(error("stateDiagram-v2\n state A {\n state A {").contains("dirinya"))
        assertTrue(error("stateDiagram-v2\n a --> --> b").contains("baris 2"))
    }

    @Test
    fun samplesAndOutline() {
        for (t in DiagramTemplates.all) {
            val d = Diagrams.parse(t.sample)
            assertEquals(t.kind, d.kind)
            assertTrue(d.scene(metrics).shapes.isNotEmpty())
        }
        assertEquals("Alur", DiagramTemplates.title("---\ntitle: Alur\n---\ngitGraph\n commit"))
        val m = MindMap.parse("<map><node TEXT=\"a\"><node TEXT=\"b\"><node TEXT=\"c\"/></node></node></map>")
        assertEquals("a\n- b\n  - c", m.outline())
    }
}
