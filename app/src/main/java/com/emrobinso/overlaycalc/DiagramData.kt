package com.emrobinso.overlaycalc

/** Pohon dari JSON atau YAML (subset blok + flow; anchor, alias, dan tag tidak didukung). */
class DataTree(override val kind: String, val root: Node) : Diagram {

    class Node(val label: String, val children: List<Node>)

    override fun scene(m: DiagramMetrics, folded: Set<String>): Scene {
        val gapX = 28 * m.unit
        val gapY = 6 * m.unit
        val padX = 8 * m.unit
        val padY = 4 * m.unit
        val out = ArrayList<Shape>()
        var bottom = 0f

        // daun disusun ke bawah berurutan; induk di tengah anak-anaknya
        fun place(n: Node, key: String, x: Float): BoxShape {
            val closed = key in folded && n.children.isNotEmpty()
            val label = if (closed) "${n.label}  ▸${n.children.size}" else n.label
            val lines = m.wrap(label, 180 * m.unit)
            val w = m.width(lines) + 2 * padX
            val h = lines.size * m.lineHeight + 2 * padY
            val top = bottom
            val kids = if (closed) emptyList() else n.children.mapIndexed { i, c -> place(c, "$key.$i", x + w + gapX) }
            val y = if (kids.isEmpty()) top else {
                maxOf(top, (kids.first().y + kids.first().h / 2 + kids.last().y + kids.last().h / 2) / 2 - h / 2)
            }
            bottom = maxOf(bottom, y + h + gapY)
            val box = BoxShape(
                x, y, w, h, if (key == "0") Fill.ACCENT else Fill.NODE, lines,
                key = if (n.children.isEmpty()) null else key
            )
            for (k in kids) {
                val a = Pt(x + w, y + h / 2)
                val b = Pt(k.x, k.y + k.h / 2)
                val mid = (a.x + b.x) / 2
                out.add(LineShape(listOf(a, Pt(mid, a.y), Pt(mid, b.y), b)))
            }
            out.add(box)
            return box
        }
        place(root, "0", 0f)
        // garis lebih dulu supaya kotak berada di atasnya
        return Scene(out.sortedBy { if (it is LineShape) 0 else 1 })
    }

    companion object {
        private const val MAX_NODES = 1500
        private const val MAX_DEPTH = 60

        fun parse(text: String): DataTree {
            val start = text.trimStart()
            val json = start.startsWith("{") || start.startsWith("[")
            val value = if (json) Json(text).document() else Yaml(text).document()
            require(value is Map<*, *> || value is List<*>) {
                "Tidak dikenali. Pakai JSON, YAML, gitGraph, atau stateDiagram"
            }
            var count = 0
            fun node(name: String, v: Any?, depth: Int): Node {
                require(++count <= MAX_NODES) { "Terlalu banyak node (maks $MAX_NODES)" }
                require(depth <= MAX_DEPTH) { "Data terlalu dalam" }
                return when (v) {
                    is Map<*, *> -> Node(
                        if (v.isEmpty()) "$name {}" else name,
                        v.entries.map { node(it.key.toString(), it.value, depth + 1) }
                    )
                    is List<*> -> Node(
                        if (v.isEmpty()) "$name []" else "$name [${v.size}]",
                        v.mapIndexed { i, c -> node("$i", c, depth + 1) }
                    )
                    is Scalar -> Node("$name: ${v.text}", emptyList())
                    else -> Node("$name: null", emptyList())
                }
            }
            val kind = if (json) "JSON" else "YAML"
            return DataTree(kind, node(kind, value, 0))
        }
    }
}

/** Nilai daun apa adanya (angka tidak diubah bentuknya). */
class Scalar(val text: String)

/** Pembaca JSON kecil; urutan kunci dipertahankan. */
class Json(private val s: String) {
    private var i = 0

    fun document(): Any? {
        val v = value(0)
        space()
        require(i == s.length) { fail("ada teks berlebih") }
        return v
    }

    private fun fail(why: String) = "JSON tidak valid (baris ${s.take(i).count { it == '\n' } + 1}): $why"

    private fun space() {
        while (i < s.length && s[i].isWhitespace()) i++
    }

    private fun eat(c: Char): Boolean {
        space()
        if (i >= s.length || s[i] != c) return false
        i++
        return true
    }

    private fun value(depth: Int): Any? {
        require(depth < 100) { fail("terlalu dalam") }
        space()
        require(i < s.length) { fail("belum lengkap") }
        return when (s[i]) {
            '{' -> {
                i++
                val map = LinkedHashMap<String, Any?>()
                if (!eat('}')) {
                    while (true) {
                        space()
                        require(i < s.length && s[i] == '"') { fail("kunci harus diapit tanda kutip") }
                        val k = string()
                        require(eat(':')) { fail("kurang tanda :") }
                        require(k !in map) { fail("kunci ganda \"$k\"") }
                        map[k] = value(depth + 1)
                        if (eat('}')) break
                        require(eat(',')) { fail("kurang , atau }") }
                    }
                }
                map
            }
            '[' -> {
                i++
                val list = ArrayList<Any?>()
                if (!eat(']')) {
                    while (true) {
                        list.add(value(depth + 1))
                        if (eat(']')) break
                        require(eat(',')) { fail("kurang , atau ]") }
                    }
                }
                list
            }
            '"' -> Scalar(string())
            else -> {
                val from = i
                while (i < s.length && s[i] !in ",]}" && !s[i].isWhitespace()) i++
                val word = s.substring(from, i)
                if (word == "null") null else {
                    require(word == "true" || word == "false" || NUMBER.matches(word)) { fail("nilai \"${word.take(20)}\" tidak dikenali") }
                    Scalar(word)
                }
            }
        }
    }

    private fun string(): String {
        i++
        val out = StringBuilder()
        while (i < s.length) {
            val c = s[i++]
            if (c == '"') return out.toString()
            require(c != '\n') { fail("teks tidak ditutup") }
            if (c != '\\') {
                out.append(c)
                continue
            }
            require(i < s.length) { fail("escape terpotong") }
            when (val e = s[i++]) {
                'n' -> out.append('\n')
                't' -> out.append('\t')
                'r' -> out.append('\r')
                'b' -> out.append('\b')
                'f' -> out.append('\u000c')
                '"', '\\', '/' -> out.append(e)
                'u' -> {
                    val code = if (i + 4 <= s.length) s.substring(i, i + 4).toIntOrNull(16) else null
                    require(code != null) { fail("\\u salah") }
                    out.append(code.toChar())
                    i += 4
                }
                else -> require(false) { fail("escape \\$e tidak dikenal") }
            }
        }
        throw IllegalArgumentException(fail("teks tidak ditutup"))
    }

    private companion object {
        val NUMBER = Regex("-?(0|[1-9]\\d*)(\\.\\d+)?([eE][+-]?\\d+)?")
    }
}

/** YAML subset: peta dan daftar blok, [..] {..} satu baris, kutip, blok | dan >. Satu dokumen. */
class Yaml(source: String) {
    private val raw = source.split('\n').toMutableList()
    private var at = 0
    private var depth = 0

    fun document(): Any? {
        skip()
        if (at < raw.size && raw[at].trimEnd() == "---") at++
        skip()
        if (at >= raw.size) return null
        val v = block(indent(raw[at]))
        skip()
        require(at >= raw.size || raw[at].trimEnd() == "...") {
            if (raw[at].trimEnd() == "---") fail("hanya satu dokumen YAML") else fail("indentasi tidak cocok")
        }
        return v
    }

    private fun fail(why: String) = "YAML tidak valid (baris ${at + 1}): $why"

    private fun skip() {
        while (at < raw.size && raw[at].trim().let { it.isEmpty() || it.startsWith("#") }) at++
    }

    private fun indent(line: String): Int {
        val n = line.indexOfFirst { it != ' ' }.let { if (it < 0) line.length else it }
        require(n >= line.length || line[n] != '\t') { fail("indentasi harus spasi, bukan tab") }
        return n
    }

    private fun isItem(t: String) = t == "-" || t.startsWith("- ")

    private fun block(level: Int): Any? {
        require(++depth < 100) { fail("terlalu dalam") }
        val t = strip(raw[at].substring(level))
        val v = when {
            isItem(t) -> sequence(level)
            colon(t) >= 0 -> mapping(level)
            else -> {
                val s = inline(t)
                at++
                s
            }
        }
        depth--
        return v
    }

    private fun sequence(level: Int): List<Any?> {
        val out = ArrayList<Any?>()
        while (true) {
            skip()
            if (at >= raw.size || indent(raw[at]) != level) break
            val t = strip(raw[at].substring(level))
            if (!isItem(t)) break
            val rest = t.substring(1).trimStart()
            if (rest.isEmpty()) {
                at++
                out.add(child(level, false))
            } else if (BLOCK.matches(rest)) {
                at++
                out.add(literal(level, rest))
            } else if (isItem(rest) || colon(rest) >= 0) {
                // "- kunci: nilai": anggap sisa baris sebagai blok baru yang menjorok
                val column = raw[at].indexOf('-') + (t.length - rest.length)
                raw[at] = " ".repeat(column) + rest
                out.add(block(column))
            } else {
                out.add(inline(rest))
                at++
            }
        }
        return out
    }

    private fun mapping(level: Int): Map<String, Any?> {
        val out = LinkedHashMap<String, Any?>()
        while (true) {
            skip()
            if (at >= raw.size || indent(raw[at]) != level) break
            val t = strip(raw[at].substring(level))
            if (isItem(t)) break
            val c = colon(t)
            require(c >= 0) { fail("diharapkan \"kunci: nilai\"") }
            val key = unquote(t.substring(0, c).trim())
            require(key !in out) { fail("kunci ganda \"$key\"") }
            val rest = t.substring(c + 1).trim()
            if (rest.isEmpty()) {
                at++
                out[key] = child(level, true)
            } else if (BLOCK.matches(rest)) {
                at++
                out[key] = literal(level, rest)
            } else {
                out[key] = inline(rest)
                at++
            }
        }
        return out
    }

    /** Nilai di baris-baris berikutnya; daftar boleh sejajar dengan kuncinya. */
    private fun child(level: Int, inMapping: Boolean): Any? {
        skip()
        if (at >= raw.size) return null
        val n = indent(raw[at])
        if (n > level) return block(n)
        if (inMapping && n == level && isItem(raw[at].substring(n).trimEnd())) return block(n)
        return null
    }

    private fun literal(level: Int, header: String): Scalar {
        val lines = ArrayList<String>()
        while (at < raw.size && (raw[at].isBlank() || indent(raw[at]) > level)) lines.add(raw[at++])
        val cut = lines.filter { it.isNotBlank() }.minOfOrNull { indent(it) } ?: 0
        val body = lines.map { it.drop(cut) }
        return Scalar(body.joinToString(if (header.startsWith(">")) " " else "\n").trimEnd())
    }

    /** Buang komentar di luar tanda kutip. */
    private fun strip(t: String): String {
        var quote = ' '
        for (i in t.indices) {
            val c = t[i]
            if (quote != ' ') {
                if (c == quote) quote = ' '
            } else if ((c == '"' || c == '\'') && (i == 0 || t[i - 1] in " [{,:-")) {
                quote = c
            } else if (c == '#' && (i == 0 || t[i - 1].isWhitespace())) {
                return t.substring(0, i).trimEnd()
            }
        }
        return t.trimEnd()
    }

    /** Posisi ':' pemisah kunci, atau -1. */
    private fun colon(t: String): Int {
        if (t.startsWith("[") || t.startsWith("{")) return -1
        var from = 0
        if (t.startsWith("\"") || t.startsWith("'")) {
            from = t.indexOf(t[0], 1)
            if (from < 0) return -1
        }
        for (i in from until t.length) if (t[i] == ':' && (i + 1 == t.length || t[i + 1] == ' ')) return i
        return -1
    }

    private fun unquote(t: String): String {
        if (t.length >= 2 && t.first() == '"' && t.last() == '"') {
            return (Json(t).document() as Scalar).text
        }
        if (t.length >= 2 && t.first() == '\'' && t.last() == '\'') return t.substring(1, t.length - 1).replace("''", "'")
        require(!t.startsWith("\"") && !t.startsWith("'")) { fail("tanda kutip tidak ditutup") }
        return t
    }

    private fun inline(t: String): Any? {
        require(!t.startsWith("&") && !t.startsWith("*") && !t.startsWith("!")) { fail("anchor/alias/tag tidak didukung") }
        if (t.startsWith("[") || t.startsWith("{")) {
            val close = if (t[0] == '[') ']' else '}'
            require(t.last() == close) { fail("[..] dan {..} harus selesai di satu baris") }
            val parts = split(t.substring(1, t.length - 1))
            require(++depth < 100) { fail("terlalu dalam") }
            val v: Any = if (t[0] == '[') parts.map { inline(it) } else {
                LinkedHashMap<String, Any?>().also { map ->
                    for (p in parts) {
                        val c = colon(p)
                        require(c >= 0) { fail("isi {..} harus \"kunci: nilai\"") }
                        map[unquote(p.substring(0, c).trim())] = inline(p.substring(c + 1).trim())
                    }
                }
            }
            depth--
            return v
        }
        if (t.isEmpty() || t == "~" || t == "null") return null
        return Scalar(unquote(t))
    }

    private fun split(t: String): List<String> {
        val out = ArrayList<String>()
        var level = 0
        var quote = ' '
        var from = 0
        for (i in t.indices) {
            val c = t[i]
            if (quote != ' ') {
                if (c == quote) quote = ' '
            } else when (c) {
                '"', '\'' -> if (t.substring(from, i).trim().let { it.isEmpty() || it.endsWith(":") }) quote = c
                '[', '{' -> level++
                ']', '}' -> level--
                ',' -> if (level == 0) {
                    out.add(t.substring(from, i).trim())
                    from = i + 1
                }
            }
        }
        require(level == 0 && quote == ' ') { fail("kurung atau kutip tidak seimbang") }
        val last = t.substring(from).trim()
        if (last.isNotEmpty()) out.add(last)
        return out
    }

    private companion object {
        val BLOCK = Regex("[|>][+-]?")
    }
}
