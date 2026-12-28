package com.emrobinso.overlaycalc

/** Model gambar diagram: daftar bentuk siap lukis. Tanpa API Android supaya bisa diuji di JVM. */
sealed class Shape

/** [fill] peran warna; [color] indeks warna cabang (-1 = warna tema); [key] != null bisa diketuk. */
class BoxShape(
    val x: Float, val y: Float, val w: Float, val h: Float,
    val fill: Fill, val lines: List<String> = emptyList(), val color: Int = -1,
    val round: Boolean = true, val key: String? = null
) : Shape()

class CircleShape(val cx: Float, val cy: Float, val r: Float, val fill: Fill, val color: Int = -1) : Shape()

class DiamondShape(val cx: Float, val cy: Float, val r: Float) : Shape()

/** points: 2 = garis lurus, 3 = kurva kuadratik, 4 = kurva kubik (x, y berurutan di [Pt]). */
class LineShape(val points: List<Pt>, val arrow: Boolean = false, val color: Int = -1, val dashed: Boolean = false) : Shape()

/** Teks berpusat di (cx, cy); [plate] memberi alas supaya terbaca di atas garis. */
class TextShape(val cx: Float, val cy: Float, val lines: List<String>, val plate: Boolean = false, val color: Int = -1) : Shape()

data class Pt(val x: Float, val y: Float)

enum class Fill { NODE, ACCENT, GROUP, NOTE, SOLID, HOLLOW }

class Scene(val shapes: List<Shape>) {
    /** kiri, atas, kanan, bawah */
    fun bounds(): FloatArray {
        var l = Float.MAX_VALUE
        var t = Float.MAX_VALUE
        var r = -Float.MAX_VALUE
        var b = -Float.MAX_VALUE
        fun add(x: Float, y: Float) {
            l = minOf(l, x); t = minOf(t, y); r = maxOf(r, x); b = maxOf(b, y)
        }
        for (s in shapes) when (s) {
            is BoxShape -> { add(s.x, s.y); add(s.x + s.w, s.y + s.h) }
            is CircleShape -> { add(s.cx - s.r, s.cy - s.r); add(s.cx + s.r, s.cy + s.r) }
            is DiamondShape -> { add(s.cx - s.r, s.cy - s.r); add(s.cx + s.r, s.cy + s.r) }
            is LineShape -> if (s.points.size == 3) {
                // kurva kuadratik tidak sampai ke titik kendalinya
                val (a, c, z) = s.points
                add(a.x, a.y); add(z.x, z.y); add((a.x + 2 * c.x + z.x) / 4, (a.y + 2 * c.y + z.y) / 4)
            } else s.points.forEach { add(it.x, it.y) }
            is TextShape -> add(s.cx, s.cy)
        }
        return if (shapes.isEmpty()) floatArrayOf(0f, 0f, 0f, 0f) else floatArrayOf(l, t, r, b)
    }
}

/** Ukuran dasar tata letak; [unit] = 1 dp dalam piksel. */
class DiagramMetrics(val unit: Float, val lineHeight: Float, val measure: (String) -> Float) {
    fun wrap(text: String, max: Float = 160 * unit): List<String> = MindLayout.wrap(text, max, measure)
    fun width(lines: List<String>): Float = lines.maxOfOrNull { measure(it) } ?: 0f
}

/** Diagram hasil baca sumber. [folded] hanya dipakai pohon JSON/YAML. */
interface Diagram {
    val kind: String
    fun scene(m: DiagramMetrics, folded: Set<String> = emptySet()): Scene
}

object Diagrams {
    const val MAX_CHARS = 200_000

    /** Ambil isi pagar ``` (bila ada) sehingga penjelasan AI di luarnya diabaikan. */
    fun clean(source: String): String {
        val text = source.replace("\r\n", "\n").replace('\r', '\n').removePrefix("\uFEFF")
        val head = text.trimStart()
        if (head.startsWith("{") || head.startsWith("[") || head.startsWith("gitGraph") || head.startsWith("stateDiagram")) {
            return text.trim('\n')
        }
        val lines = text.split('\n')
        val open = lines.indexOfFirst { it.trimStart().startsWith("```") }
        if (open < 0) return text.trim('\n')
        val rest = lines.drop(open + 1)
        val close = rest.indexOfFirst { it.trim() == "```" }
        require(close >= 0) { "Pagar ``` tidak ditutup" }
        return rest.take(close).joinToString("\n").trim('\n')
    }

    /** Baris mermaid beserta nomornya, tanpa frontmatter, komentar %%, dan baris kosong. */
    fun mermaidLines(source: String): List<Pair<Int, String>> {
        val all = source.split('\n').mapIndexed { i, s -> i + 1 to s.trim() }.filter { it.second.isNotEmpty() }
        var start = 0
        if (all.firstOrNull()?.second == "---") {
            val end = all.drop(1).indexOfFirst { it.second == "---" }
            if (end >= 0) start = end + 2
        }
        return all.drop(start).filter { !it.second.startsWith("%%") }
    }

    /** Melempar IllegalArgumentException dengan pesan untuk pengguna. */
    fun parse(source: String): Diagram {
        require(source.isNotBlank()) { "Teks masih kosong" }
        require(source.length <= MAX_CHARS) { "Teks terlalu besar (maks 200 ribu karakter)" }
        val text = clean(source)
        require(text.isNotBlank()) { "Teks masih kosong" }
        val head = mermaidLines(text).firstOrNull()?.second ?: ""
        val word = head.takeWhile { it.isLetterOrDigit() || it == '-' }
        return when {
            word == "gitGraph" -> GitGraph.parse(text)
            word == "stateDiagram" || word == "stateDiagram-v2" -> StateDiagram.parse(text)
            word in OTHER_MERMAID -> throw IllegalArgumentException("Jenis mermaid \"$word\" belum didukung")
            else -> DataTree.parse(text)
        }
    }

    private val OTHER_MERMAID = setOf(
        "graph", "flowchart", "sequenceDiagram", "classDiagram", "erDiagram", "gantt", "pie",
        "journey", "mindmap", "timeline", "quadrantChart", "requirementDiagram", "C4Context"
    )
}
