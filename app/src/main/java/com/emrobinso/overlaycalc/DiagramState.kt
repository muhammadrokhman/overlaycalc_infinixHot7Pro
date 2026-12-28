package com.emrobinso.overlaycalc

/** Mermaid stateDiagram: transisi, [*], state bersarang, choice/fork/join, paralel (--), note. */
class StateDiagram(val horizontal: Boolean, val root: State, val edges: List<Edge>) : Diagram {

    enum class Type { NORMAL, START, END, CHOICE, BAR, REGION }

    class State(val id: String, var type: Type, var parent: State?) {
        var title: String? = null
        val details = ArrayList<String>()
        val notes = ArrayList<String>()
        val children = ArrayList<State>()
    }

    class Edge(val from: State, val to: State, val label: String)

    override val kind: String get() = "stateDiagram"

    private class Placed(val x: Float, val y: Float, val w: Float, val h: Float) {
        val cx: Float get() = x + w / 2
        val cy: Float get() = y + h / 2
    }

    private class Sized(val w: Float, val h: Float, val kids: List<Pair<State, Pt>>)

    override fun scene(m: DiagramMetrics, folded: Set<String>): Scene {
        val u = m.unit
        val sizes = HashMap<State, Sized>()
        val pad = 10 * u
        val head = m.lineHeight + 8 * u

        fun lines(s: State): List<String> =
            m.wrap(s.title ?: s.id) + s.details.flatMap { m.wrap(it) }

        fun size(s: State): Sized {
            val sized = if (s.children.isNotEmpty()) {
                val inner = arrange(s, s.children.associateWith { size(it) }, m)
                val title = if (s.type == Type.REGION) 0f else head
                val w = maxOf(inner.w, if (title > 0) m.width(lines(s)) else 0f) + 2 * pad
                val shift = (w - inner.w) / 2
                Sized(w, inner.h + title + 2 * pad, inner.kids.map { it.first to Pt(it.second.x + shift, it.second.y + title + pad) })
            } else when (s.type) {
                Type.START, Type.END -> Sized(18 * u, 18 * u, emptyList())
                Type.CHOICE -> Sized(26 * u, 26 * u, emptyList())
                Type.BAR -> if (horizontal) Sized(7 * u, 56 * u, emptyList()) else Sized(56 * u, 7 * u, emptyList())
                else -> {
                    val t = lines(s)
                    Sized(maxOf(m.width(t), 24 * u) + 2 * pad, t.size * m.lineHeight + 12 * u, emptyList())
                }
            }
            sizes[s] = sized
            return sized
        }
        val top = arrange(root, root.children.associateWith { size(it) }, m)

        val placed = LinkedHashMap<State, Placed>()
        fun place(s: State, x: Float, y: Float) {
            val z = sizes.getValue(s)
            placed[s] = Placed(x, y, z.w, z.h)
            for ((k, at) in z.kids) place(k, x + at.x, y + at.y)
        }
        for ((s, at) in top.kids) place(s, at.x, at.y)

        val groups = ArrayList<Shape>()
        val lines = ArrayList<Shape>()
        val nodes = ArrayList<Shape>()
        val labels = ArrayList<Shape>()

        for ((s, b) in placed) {
            when {
                s.type == Type.REGION -> if (s.parent!!.children.first() !== s) {
                    val outer = placed.getValue(s.parent!!)
                    groups.add(LineShape(listOf(Pt(outer.x, b.y - 4 * u), Pt(outer.x + outer.w, b.y - 4 * u)), dashed = true))
                }
                s.children.isNotEmpty() -> {
                    groups.add(BoxShape(b.x, b.y, b.w, b.h, Fill.GROUP))
                    groups.add(TextShape(b.cx, b.y + head / 2, m.wrap(s.title ?: s.id).take(1)))
                    groups.add(LineShape(listOf(Pt(b.x, b.y + head), Pt(b.x + b.w, b.y + head))))
                }
                s.type == Type.START -> nodes.add(CircleShape(b.cx, b.cy, b.w / 2, Fill.SOLID))
                s.type == Type.END -> {
                    nodes.add(CircleShape(b.cx, b.cy, b.w / 2, Fill.HOLLOW))
                    nodes.add(CircleShape(b.cx, b.cy, b.w / 4, Fill.SOLID))
                }
                s.type == Type.CHOICE -> nodes.add(DiamondShape(b.cx, b.cy, b.w / 2))
                s.type == Type.BAR -> nodes.add(BoxShape(b.x, b.y, b.w, b.h, Fill.SOLID, round = false))
                else -> nodes.add(BoxShape(b.x, b.y, b.w, b.h, Fill.NODE, lines(s)))
            }
            if (s.notes.isNotEmpty()) {
                val text = s.notes.flatMap { m.wrap(it, 140 * u) }
                val w = m.width(text) + 12 * u
                val h = text.size * m.lineHeight + 8 * u
                val box = if (horizontal) BoxShape(b.cx - w / 2, b.y + b.h + 4 * u, w, h, Fill.NOTE, text)
                else BoxShape(b.x + b.w + 6 * u, b.cy - h / 2, w, h, Fill.NOTE, text)
                labels.add(box)
            }
        }

        val pairs = edges.map { it.from to it.to }.toSet()
        for (e in edges) {
            val a = placed.getValue(e.from)
            val b = placed.getValue(e.to)
            val label = if (e.label.isEmpty()) emptyList() else m.wrap(e.label, 120 * u)
            if (e.from === e.to) {
                // diagram mendatar: lingkaran di atas; tegak: di kanan
                val points = if (horizontal) {
                    listOf(Pt(a.cx - 6 * u, a.y), Pt(a.cx - 18 * u, a.y - 28 * u), Pt(a.cx + 18 * u, a.y - 28 * u), Pt(a.cx + 6 * u, a.y))
                } else {
                    val x = a.x + a.w
                    listOf(Pt(x, a.cy - 6 * u), Pt(x + 28 * u, a.cy - 18 * u), Pt(x + 28 * u, a.cy + 18 * u), Pt(x, a.cy + 6 * u))
                }
                lines.add(LineShape(points, arrow = true))
                if (label.isNotEmpty()) {
                    val spot = if (horizontal) Pt(a.cx, a.y - 22 * u - label.size * m.lineHeight / 2)
                    else Pt(a.x + a.w + 24 * u + m.width(label) / 2, a.cy)
                    labels.add(TextShape(spot.x, spot.y, label, plate = true))
                }
                continue
            }
            // kotak yang tidak boleh ditembus panah ini
            val obstacles = placed.filter { (k, _) ->
                k.type != Type.REGION && !related(k, e.from) && !related(k, e.to)
            }.values
            // panah balik dan pasangan dua arah selalu dilengkungkan
            val back = if (horizontal) b.cx < a.cx else b.cy < a.cy
            val curved = back || (e.to to e.from) in pairs
            val bends = listOf(0f, 36f, -36f, 80f, -80f, 140f, -140f, 220f, -220f, 320f, -320f)
                .filter { !curved || it > 0f }
            var path = route(a, b, bends.first() * u)
            for (bend in bends) {
                val next = route(a, b, bend * u)
                if (obstacles.none { hits(next, it, 6 * u) }) {
                    path = next
                    break
                }
            }
            lines.add(LineShape(path, arrow = true))
            if (label.isNotEmpty()) {
                // geser label sepanjang garis bila menimpa kotak
                val w = m.width(label) / 2
                val h = label.size * m.lineHeight / 2
                val spot = listOf(0.5f, 0.35f, 0.65f, 0.25f, 0.75f).map { at(path, it) }.let { spots ->
                    spots.firstOrNull { c ->
                        placed.none { (k, q) ->
                            k.children.isEmpty() && c.x + w > q.x && c.x - w < q.x + q.w && c.y + h > q.y && c.y - h < q.y + q.h
                        }
                    } ?: spots.first()
                }
                labels.add(TextShape(spot.x, spot.y, label, plate = true))
            }
        }
        return Scene(groups + lines + nodes + labels)
    }

    /** [a] sama dengan, di dalam, atau membungkus [b]. */
    private fun related(a: State, b: State): Boolean {
        fun inside(x: State?, y: State): Boolean = x != null && (x === y || inside(x.parent, y))
        return inside(a, b) || inside(b, a)
    }

    /** Lurus bila [bend] 0, selain itu kurva kuadratik yang menyimpang ke samping. */
    private fun route(a: Placed, b: Placed, bend: Float): List<Pt> {
        val dx = b.cx - a.cx
        val dy = b.cy - a.cy
        val length = maxOf(1f, kotlin.math.hypot(dx, dy))
        if (bend == 0f) return listOf(border(a, Pt(b.cx, b.cy)), border(b, Pt(a.cx, a.cy)))
        val control = Pt((a.cx + b.cx) / 2 - dy / length * bend, (a.cy + b.cy) / 2 + dx / length * bend)
        return listOf(border(a, control), control, border(b, control))
    }

    private fun at(path: List<Pt>, t: Float): Pt {
        if (path.size == 2) return Pt(path[0].x + (path[1].x - path[0].x) * t, path[0].y + (path[1].y - path[0].y) * t)
        val r = 1 - t
        return Pt(
            r * r * path[0].x + 2 * r * t * path[1].x + t * t * path[2].x,
            r * r * path[0].y + 2 * r * t * path[1].y + t * t * path[2].y
        )
    }

    private fun hits(path: List<Pt>, box: Placed, margin: Float): Boolean = (1..39).any {
        val q = at(path, it / 40f)
        q.x > box.x - margin && q.x < box.x + box.w + margin && q.y > box.y - margin && q.y < box.y + box.h + margin
    }

    /** Titik di tepi kotak pada garis dari pusatnya menuju [to]. */
    private fun border(b: Placed, to: Pt): Pt {
        val dx = to.x - b.cx
        val dy = to.y - b.cy
        if (dx == 0f && dy == 0f) return Pt(b.cx, b.cy)
        val t = minOf(
            if (dx == 0f) Float.MAX_VALUE else b.w / 2 / kotlin.math.abs(dx),
            if (dy == 0f) Float.MAX_VALUE else b.h / 2 / kotlin.math.abs(dy)
        )
        return Pt(b.cx + dx * t, b.cy + dy * t)
    }

    /** Ancestor [s] yang menjadi anak langsung [scope]. */
    private fun lift(s: State, scope: State): State? {
        var n: State? = s
        while (n != null && n.parent !== scope) n = n.parent
        return n
    }

    /** Tata letak berlapis untuk anak-anak [scope]. */
    private fun arrange(scope: State, sizes: Map<State, Sized>, m: DiagramMetrics): Sized {
        val kids = scope.children
        val next = kids.associateWith { LinkedHashSet<State>() }
        for (e in edges) {
            val a = lift(e.from, scope) ?: continue
            val b = lift(e.to, scope) ?: continue
            if (a !== b) next.getValue(a).add(b)
        }
        // buang panah balik (siklus) lalu peringkat = jalur terpanjang
        val seen = HashMap<State, Boolean>()
        val order = ArrayList<State>()
        val forward = kids.associateWith { ArrayList<State>() }
        fun visit(s: State) {
            seen[s] = true
            for (t in next.getValue(s)) {
                if (seen[t] == true) continue
                forward.getValue(s).add(t)
                if (t !in seen) visit(t)
            }
            seen[s] = false
            order.add(s)
        }
        val start = kids.sortedBy { if (it.type == Type.START) 0 else 1 }
        for (s in start) if (s !in seen) visit(s)
        val rank = HashMap<State, Int>()
        for (s in order.asReversed()) {
            for (t in forward.getValue(s)) rank[t] = maxOf(rank[t] ?: 0, (rank[s] ?: 0) + 1)
        }
        // wilayah paralel tidak saling terhubung: selalu bertumpuk ke bawah
        if (kids.isNotEmpty() && kids.all { it.type == Type.REGION }) {
            val wide = kids.maxOf { sizes.getValue(it).w }
            var y = 0f
            val stacked = kids.map { s ->
                val at = Pt((wide - sizes.getValue(s).w) / 2, y)
                y += sizes.getValue(s).h + 8 * m.unit
                s to at
            }
            return Sized(wide, y - 8 * m.unit, stacked)
        }

        val layers = kids.groupBy { rank[it] ?: 0 }.toSortedMap().values.map { it.toMutableList() }
        val index = HashMap<State, Float>()
        for (layer in layers) {
            val wish = layer.associateWith { s ->
                val from = forward.entries.filter { s in it.value }.mapNotNull { index[it.key] }
                if (from.isEmpty()) Float.MAX_VALUE else from.average().toFloat()
            }
            layer.sortBy { wish.getValue(it) }
            layer.forEachIndexed { i, s -> index[s] = i - (layer.size - 1) / 2f }
        }

        val u = m.unit
        val longest = edges.filter { it.from.parent === scope || it.to.parent === scope }
            .maxOfOrNull { m.measure(it.label) } ?: 0f
        val rankGap = if (horizontal) maxOf(46 * u, minOf(longest, 120 * u) + 24 * u) else 46 * u
        val nodeGap = if (horizontal) 24 * u else maxOf(30 * u, minOf(longest, 120 * u) / 2)
        fun main(s: State) = if (horizontal) sizes.getValue(s).w else sizes.getValue(s).h
        fun cross(s: State) = if (horizontal) sizes.getValue(s).h else sizes.getValue(s).w
        val spans = layers.map { l -> l.sumOf { cross(it).toDouble() }.toFloat() + nodeGap * (l.size - 1) }
        val span = spans.maxOrNull() ?: 0f

        val out = ArrayList<Pair<State, Pt>>()
        var a = 0f
        layers.forEachIndexed { i, layer ->
            val thick = layer.maxOf { main(it) }
            var c = (span - spans[i]) / 2
            for (s in layer) {
                val at = a + (thick - main(s)) / 2
                out.add(s to if (horizontal) Pt(at, c) else Pt(c, at))
                c += cross(s) + nodeGap
            }
            a += thick + rankGap
        }
        val total = maxOf(0f, a - rankGap)
        return if (horizontal) Sized(total, span, out) else Sized(span, total, out)
    }

    companion object {
        private const val MAX_STATES = 200
        private const val MAX_DEPTH = 12
        private const val ID = "(\\[\\*]|[^\\s:{}\\[\\]<>\"-]+(?:-[^\\s:{}\\[\\]<>\"-]+)*)"
        private val EDGE = Regex("^$ID(?::::\\S+?)?\\s*-->\\s*$ID(?::::[^\\s:]+)?\\s*(?::\\s*(.*))?$")
        private val NAMED = Regex("^state\\s+\"([^\"]*)\"\\s+as\\s+$ID\\s*(\\{)?$")
        private val DECLARE = Regex("^state\\s+$ID\\s*(<<\\w+>>|\\[\\[\\w+]])?\\s*(\\{)?$")
        private val DESCRIBE = Regex("^$ID\\s*:(?!::)\\s*(.*)$")
        private val NOTE = Regex("^note\\s+(?:left|right)\\s+of\\s+$ID\\s*(?::\\s*(.*))?$")
        private val PLAIN = Regex("^$ID(?::::\\S+)?$")
        private val IGNORE = listOf("classDef ", "class ", "style ", "hide ", "scale ", "accTitle", "accDescr", "click ")

        private fun breaks(s: String) = s.replace(Regex("<br\\s*/?>|\\\\n"), "\n").trim()

        fun parse(text: String): StateDiagram {
            val lines = Diagrams.mermaidLines(text)
            require(lines.isNotEmpty() && lines[0].second.startsWith("stateDiagram")) { "Harus diawali stateDiagram" }
            val root = State("", Type.NORMAL, null)
            val states = LinkedHashMap<String, State>()
            val edges = ArrayList<Edge>()
            val stack = ArrayList<State>().apply { add(root) }
            // wilayah aktif tiap state bersarang yang memakai "--"
            val region = HashMap<State, State>()
            var horizontal = false
            var noteOn: State? = null
            val note = ArrayList<String>()
            var count = 0

            for ((n, line) in lines.drop(1)) {
                fun fail(why: String): Nothing = throw IllegalArgumentException("stateDiagram baris $n: $why")
                fun scope(): State = region[stack.last()] ?: stack.last()
                fun make(id: String, type: Type, parent: State): State {
                    if (++count > MAX_STATES) fail("terlalu banyak state (maks $MAX_STATES)")
                    return State(id, type, parent).also { parent.children.add(it) }
                }
                fun state(id: String): State = states[id] ?: make(id, Type.NORMAL, scope()).also { states[id] = it }
                /** [*] berbeda untuk awal dan akhir, dan tiap cakupan punya sendiri. */
                fun end(id: String, from: Boolean): State {
                    if (id != "[*]") return state(id)
                    val type = if (from) Type.START else Type.END
                    return scope().children.firstOrNull { it.type == type } ?: make("[*]", type, scope())
                }
                fun open(s: State) {
                    var p: State? = scope()
                    while (p != null) {
                        if (p === s) fail("state \"${s.id}\" tidak bisa berada di dalam dirinya")
                        p = p.parent
                    }
                    if (stack.size > MAX_DEPTH) fail("terlalu dalam")
                    stack.add(s)
                }
                /** State yang dideklarasikan di dalam blok pindah ke blok itu. */
                fun adopt(s: State) {
                    val here = scope()
                    if (s.parent === here || here === root || s === here) return
                    var p: State? = here
                    while (p != null) {
                        if (p === s) return
                        p = p.parent
                    }
                    s.parent?.children?.remove(s)
                    s.parent = here
                    here.children.add(s)
                }

                val noting = noteOn
                if (noting != null) {
                    if (line == "end note") {
                        noting.notes.add(note.joinToString("\n"))
                        noteOn = null
                        note.clear()
                    } else note.add(breaks(line))
                    continue
                }
                if (line == "}") {
                    if (stack.size == 1) fail("\"}\" tanpa pasangan")
                    region.remove(stack.removeAt(stack.lastIndex))
                    continue
                }
                if (line == "--") {
                    val owner = stack.last()
                    if (owner === root) fail("\"--\" hanya di dalam state { }")
                    if (owner !in region) {
                        val first = State("${owner.id}#0", Type.REGION, owner)
                        for (c in owner.children) {
                            c.parent = first
                            first.children.add(c)
                        }
                        owner.children.clear()
                        owner.children.add(first)
                    }
                    region[owner] = make("${owner.id}#${owner.children.size}", Type.REGION, owner)
                    continue
                }
                if (line.startsWith("direction ")) {
                    val d = line.removePrefix("direction ").trim()
                    if (d !in listOf("LR", "RL", "TB", "BT", "TD")) fail("arah tidak dikenali")
                    if (stack.size == 1) horizontal = d == "LR" || d == "RL"
                    continue
                }
                if (IGNORE.any { line.startsWith(it) }) continue

                NOTE.find(line)?.let {
                    val s = state(it.groupValues[1])
                    if (it.groups[2] == null) noteOn = s else s.notes.add(breaks(it.groupValues[2]))
                } ?: EDGE.find(line)?.let {
                    val from = end(it.groupValues[1], true)
                    val to = end(it.groupValues[2], false)
                    if (edges.size >= 400) fail("terlalu banyak transisi")
                    edges.add(Edge(from, to, breaks(it.groupValues[3])))
                } ?: NAMED.find(line)?.let {
                    val s = state(it.groupValues[2])
                    adopt(s)
                    s.title = breaks(it.groupValues[1])
                    if (it.groupValues[3] == "{") open(s)
                } ?: DECLARE.find(line)?.let {
                    val s = state(it.groupValues[1])
                    adopt(s)
                    when (it.groupValues[2].trim('<', '>', '[', ']')) {
                        "choice" -> s.type = Type.CHOICE
                        "fork", "join" -> s.type = Type.BAR
                        "" -> {}
                        else -> fail("penanda ${it.groupValues[2]} tidak dikenali")
                    }
                    if (it.groupValues[3] == "{") open(s)
                } ?: DESCRIBE.find(line)?.let {
                    state(it.groupValues[1]).details.add(breaks(it.groupValues[2]))
                } ?: PLAIN.find(line)?.let {
                    state(it.groupValues[1])
                } ?: fail("tidak dimengerti: ${line.take(40)}")
            }
            require(noteOn == null) { "stateDiagram: note belum ditutup dengan \"end note\"" }
            require(stack.size == 1) { "stateDiagram: ada \"{\" yang belum ditutup" }
            require(root.children.isNotEmpty()) { "stateDiagram masih kosong" }
            return StateDiagram(horizontal, root, edges)
        }
    }
}
