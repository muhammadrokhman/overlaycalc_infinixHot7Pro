package com.emrobinso.overlaycalc

import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.ErrorHandler
import org.xml.sax.SAXParseException
import java.io.ByteArrayInputStream
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Mindmap FreeMind (.mm). Modelnya pohon DOM apa adanya, sehingga atribut dan elemen
 * yang belum didukung (ikon, warna, richcontent, arrowlink, dll.) ikut tersimpan.
 * Tanpa API Android supaya bisa diuji di JVM.
 */
class MindMap private constructor(private val doc: Document, val root: Element) {

    fun children(n: Element): List<Element> = elements(n, "node")

    fun text(n: Element): String {
        if (n.hasAttribute("TEXT")) return n.getAttribute("TEXT")
        val rich = elements(n, "richcontent").firstOrNull { it.getAttribute("TYPE") == "NODE" } ?: return ""
        return (rich.textContent ?: "").trim().replace(Regex("\\s+"), " ")
    }

    /** Teks node untuk disalin; [withChildren] menambahkan anak langsung (satu tingkat) sebagai daftar. */
    fun copyText(n: Element, withChildren: Boolean): String {
        if (!withChildren) return text(n)
        return (listOf(text(n)) + children(n).map { "- " + text(it) }).joinToString("\n")
    }

    /** Seluruh pohon sebagai daftar menjorok; baris akar tanpa tanda. */
    fun outline(): String {
        val out = StringBuilder(text(root))
        fun add(n: Element, indent: String) {
            for (c in children(n)) {
                out.append('\n').append(indent).append("- ").append(text(c).replace("\n", " "))
                add(c, "$indent  ")
            }
        }
        add(root, "")
        return out.toString()
    }

    fun setText(n: Element, value: String) {
        // isi richcontent digantikan teks biasa; catatan (TYPE="NOTE") tetap ada
        elements(n, "richcontent").filter { it.getAttribute("TYPE") == "NODE" }.forEach { n.removeChild(it) }
        n.setAttribute("TEXT", value)
    }

    fun isFolded(n: Element): Boolean = n !== root && n.getAttribute("FOLDED") == "true"

    fun toggleFold(n: Element) {
        if (n === root || children(n).isEmpty()) return
        if (isFolded(n)) n.removeAttribute("FOLDED") else n.setAttribute("FOLDED", "true")
    }

    /** Cabang utama beserta sisinya (1 kanan, -1 kiri). Tanpa POSITION dibagi bergantian. */
    fun branches(): List<Pair<Element, Int>> {
        var auto = 1
        return children(root).map { c ->
            val side = when (c.getAttribute("POSITION")) {
                "right" -> 1
                "left" -> -1
                else -> auto.also { auto = -auto }
            }
            c to side
        }
    }

    fun addChild(parent: Element, value: String): Element {
        val child = doc.createElement("node")
        child.setAttribute("TEXT", value)
        if (parent === root) {
            val sides = branches()
            val right = sides.count { it.second > 0 }
            child.setAttribute("POSITION", if (right <= sides.size - right) "right" else "left")
        }
        parent.removeAttribute("FOLDED")
        parent.appendChild(child)
        return child
    }

    /** false untuk akar. */
    fun remove(n: Element): Boolean {
        if (n === root) return false
        n.parentNode?.removeChild(n) ?: return false
        return true
    }

    fun toXml(): String {
        val out = StringBuilder()
        write(doc.documentElement, out)
        return out.append('\n').toString()
    }

    private fun write(n: Node, out: StringBuilder) {
        when (n.nodeType) {
            Node.ELEMENT_NODE -> {
                out.append('<').append(n.nodeName)
                val attrs = n.attributes
                for (i in 0 until attrs.length) {
                    val a = attrs.item(i)
                    out.append(' ').append(a.nodeName).append("=\"")
                    escape(a.nodeValue ?: "", out, true)
                    out.append('"')
                }
                if (n.firstChild == null) {
                    out.append("/>")
                    return
                }
                out.append('>')
                var c = n.firstChild
                while (c != null) {
                    write(c, out)
                    c = c.nextSibling
                }
                out.append("</").append(n.nodeName).append('>')
            }
            Node.TEXT_NODE -> escape(n.nodeValue ?: "", out, false)
            Node.CDATA_SECTION_NODE -> out.append("<![CDATA[").append(n.nodeValue).append("]]>")
            Node.COMMENT_NODE -> out.append("<!--").append(n.nodeValue).append("-->")
            Node.PROCESSING_INSTRUCTION_NODE -> out.append("<?").append(n.nodeName).append(' ').append(n.nodeValue).append("?>")
            else -> {}
        }
    }

    private fun escape(s: String, out: StringBuilder, attribute: Boolean) {
        for (ch in s) {
            when {
                ch == '&' -> out.append("&amp;")
                ch == '<' -> out.append("&lt;")
                ch == '>' -> out.append("&gt;")
                ch == '"' && attribute -> out.append("&quot;")
                ch == '\r' -> out.append("&#xd;")
                (ch == '\n' || ch == '\t') && attribute -> out.append("&#x").append(ch.code.toString(16)).append(';')
                else -> out.append(ch)
            }
        }
    }

    companion object {
        private const val MAX_CHARS = 5_000_000
        private const val MAX_DEPTH = 100

        /**
         * Baca .mm. Teks di luar <map>…</map> (penjelasan AI, pagar ```) diabaikan.
         * Melempar IllegalArgumentException dengan pesan untuk pengguna.
         */
        fun parse(source: String): MindMap {
            require(source.isNotBlank()) { "Teks masih kosong" }
            require(source.length <= MAX_CHARS) { "Teks terlalu besar" }
            val start = Regex("<map[\\s>]").find(source)?.range?.first
            val end = source.lastIndexOf("</map>")
            require(start != null && end > start) { "Tidak ditemukan <map> … </map> yang lengkap" }
            val xml = source.substring(start, end + "</map>".length)
            require(!xml.contains("<!DOCTYPE") && !xml.contains("<!ENTITY")) { "DOCTYPE/ENTITY tidak didukung" }
            val doc = try {
                val builder = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                builder.setErrorHandler(object : ErrorHandler {
                    override fun warning(e: SAXParseException) {}
                    override fun error(e: SAXParseException) = throw e
                    override fun fatalError(e: SAXParseException) = throw e
                })
                builder.parse(ByteArrayInputStream(xml.toByteArray(Charsets.UTF_8)))
            } catch (e: Exception) {
                val line = (e as? SAXParseException)?.lineNumber ?: -1
                throw IllegalArgumentException("XML tidak valid" + if (line > 0) " (baris $line)" else "")
            }
            val roots = elements(doc.documentElement, "node")
            require(roots.size == 1) { "Harus ada tepat satu node akar" }
            require(depthOk(roots[0], 0)) { "Cabang terlalu dalam" }
            return MindMap(doc, roots[0])
        }

        fun blank(title: String): MindMap {
            val m = parse("<map version=\"1.0.1\"><node TEXT=\"x\"/></map>")
            m.setText(m.root, title)
            return m
        }

        private fun depthOk(n: Element, depth: Int): Boolean =
            depth < MAX_DEPTH && elements(n, "node").all { depthOk(it, depth + 1) }

        private fun elements(n: Element, tag: String): List<Element> {
            val out = ArrayList<Element>()
            var c = n.firstChild
            while (c != null) {
                if (c is Element && c.tagName == tag) out.add(c)
                c = c.nextSibling
            }
            return out
        }
    }
}

/** Kotak satu node pada bidang gambar. side: 0 akar, 1 kanan, -1 kiri. */
class MindBox(
    val node: Element,
    val lines: List<String>,
    val x: Float,
    val y: Float,
    val w: Float,
    val h: Float,
    val side: Int,
    val parent: MindBox?,
    val hasChildren: Boolean,
    val folded: Boolean
) {
    val centerY: Float get() = y + h / 2
}

class MindMetrics(
    val lineHeight: Float,
    val padX: Float,
    val padY: Float,
    val gapX: Float,
    val gapY: Float,
    val maxTextWidth: Float
)

/** Tata letak dua sisi; akar berpusat di (0, 0). */
object MindLayout {
    private const val MAX_LINES = 6

    fun wrap(text: String, max: Float, measure: (String) -> Float): List<String> {
        val out = ArrayList<String>()
        for (para in text.split('\n')) {
            var line = ""
            for (word in para.split(' ').filter { it.isNotEmpty() }) {
                val joined = if (line.isEmpty()) word else "$line $word"
                if (measure(joined) <= max) {
                    line = joined
                    continue
                }
                if (line.isNotEmpty()) out.add(line)
                var rest = word
                while (rest.length > 1 && measure(rest) > max) {
                    var n = rest.length - 1
                    while (n > 1 && measure(rest.substring(0, n)) > max) n--
                    out.add(rest.substring(0, n))
                    rest = rest.substring(n)
                }
                line = rest
            }
            out.add(line)
        }
        if (out.size <= MAX_LINES) return out
        return out.take(MAX_LINES - 1) + (out[MAX_LINES - 1] + "…")
    }

    private class Item(
        val node: Element,
        val lines: List<String>,
        val w: Float,
        val h: Float,
        val kids: List<Item>,
        val total: Float,
        val hasChildren: Boolean,
        val folded: Boolean
    )

    fun layout(map: MindMap, m: MindMetrics, measure: (String) -> Float): List<MindBox> {
        fun item(n: Element, children: List<Element>): Item {
            val lines = wrap(map.text(n), m.maxTextWidth, measure)
            val w = maxOf(lines.maxOf { measure(it) }, m.lineHeight) + 2 * m.padX
            val h = lines.size * m.lineHeight + 2 * m.padY
            val folded = map.isFolded(n)
            val kids = if (folded) emptyList() else children.map { item(it, map.children(it)) }
            return Item(n, lines, w, h, kids, maxOf(h, stack(kids, m.gapY)), children.isNotEmpty(), folded)
        }

        val out = ArrayList<MindBox>()
        val branches = map.branches()
        val root = item(map.root, emptyList())
        val rootBox = MindBox(map.root, root.lines, -root.w / 2, -root.h / 2, root.w, root.h, 0, null, branches.isNotEmpty(), false)
        out.add(rootBox)

        fun place(it: Item, parent: MindBox, side: Int, top: Float) {
            val x = if (side > 0) parent.x + parent.w + m.gapX else parent.x - m.gapX - it.w
            val box = MindBox(it.node, it.lines, x, top + (it.total - it.h) / 2, it.w, it.h, side, parent, it.hasChildren, it.folded)
            out.add(box)
            var y = top + (it.total - stack(it.kids, m.gapY)) / 2
            for (k in it.kids) {
                place(k, box, side, y)
                y += k.total + m.gapY
            }
        }

        for (side in intArrayOf(1, -1)) {
            val items = branches.filter { it.second == side }.map { item(it.first, map.children(it.first)) }
            var y = -stack(items, m.gapY) / 2
            for (i in items) {
                place(i, rootBox, side, y)
                y += i.total + m.gapY
            }
        }
        return out
    }

    private fun stack(items: List<Item>, gap: Float): Float =
        if (items.isEmpty()) 0f else items.sumOf { it.total.toDouble() }.toFloat() + gap * (items.size - 1)
}

/** Berkas di penyimpanan internal (mindmap .mm, diagram .txt); nama = nama berkas. */
class MindStore(private val dir: File, private val ext: String = ".mm", private val fallback: String = "Mindmap") {
    private fun file(name: String) = File(dir, "$name$ext")

    /** Terbaru lebih dulu. */
    fun list(): List<String> =
        (dir.listFiles() ?: emptyArray())
            .filter { it.isFile && it.name.endsWith(ext) }
            .sortedByDescending { it.lastModified() }
            .map { it.name.removeSuffix(ext) }

    fun exists(name: String): Boolean = name.isNotEmpty() && file(name).isFile

    fun read(name: String): String = file(name).readText()

    fun write(name: String, xml: String) {
        dir.mkdirs()
        val tmp = File(dir, "$name.tmp")
        tmp.writeText(xml)
        check(tmp.renameTo(file(name))) { "Gagal menyimpan" }
    }

    /** Simpan sebagai mindmap baru tanpa menimpa yang lain; mengembalikan namanya. */
    fun create(wanted: String, xml: String): String {
        val name = freeName(wanted)
        write(name, xml)
        return name
    }

    fun rename(old: String, wanted: String): String {
        if (cleanName(wanted, fallback) == old) return old
        val name = freeName(wanted)
        check(file(old).renameTo(file(name))) { "Gagal mengganti nama" }
        return name
    }

    fun delete(name: String) {
        file(name).delete()
    }

    private fun freeName(wanted: String): String {
        val base = cleanName(wanted, fallback)
        var name = base
        var i = 2
        while (file(name).exists()) name = "$base ($i)".also { i++ }
        return name
    }

    companion object {
        fun cleanName(raw: String, fallback: String = "Mindmap"): String =
            raw.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]+"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
                .trimStart('.')
                .take(50)
                .trim()
                .ifEmpty { fallback }
    }
}
