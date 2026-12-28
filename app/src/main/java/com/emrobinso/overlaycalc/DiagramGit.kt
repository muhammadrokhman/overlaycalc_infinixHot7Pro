package com.emrobinso.overlaycalc

/** Mermaid gitGraph: commit, branch, checkout/switch, merge, cherry-pick; arah LR atau TB. */
class GitGraph(val vertical: Boolean, val branches: List<String>, val commits: List<Commit>) : Diagram {

    class Commit(
        val id: String,
        val branch: String,
        val parents: List<Commit>,
        val tag: String,
        val type: String,
        val label: String,
        val picked: Boolean = false
    ) {
        val merge: Boolean get() = !picked && parents.size > 1
    }

    override val kind: String get() = "gitGraph"

    override fun scene(m: DiagramMetrics, folded: Set<String>): Scene {
        val u = m.unit
        val r = 8 * u
        val out = ArrayList<Shape>()
        val texts = ArrayList<Shape>()
        val nameWidth = m.width(branches) + 20 * u
        val labelWidth = commits.maxOfOrNull { maxOf(m.measure(it.label), m.measure(it.tag)) } ?: 0f
        // jarak antar commit mengikuti label terpanjang supaya tidak bertumpuk
        val step = if (vertical) maxOf(44 * u, 3 * m.lineHeight) else maxOf(44 * u, minOf(labelWidth, 110 * u) + 14 * u)
        val lane = if (vertical) maxOf(70 * u, minOf(labelWidth + 40 * u, 160 * u), nameWidth) else 3 * m.lineHeight + 2 * r
        val first = if (vertical) 2 * m.lineHeight + 20 * u else nameWidth + step / 2
        fun at(along: Float, l: Int) = if (vertical) Pt(l * lane, along) else Pt(along, l * lane)

        val pos = HashMap<Commit, Pt>()
        commits.forEachIndexed { i, c -> pos[c] = at(first + i * step, branches.indexOf(c.branch)) }
        val end = first + maxOf(0, commits.size - 1) * step + step / 2

        branches.forEachIndexed { l, name ->
            val a = at(if (vertical) m.lineHeight else nameWidth, l)
            out.add(LineShape(listOf(a, at(end, l)), color = l, dashed = true))
            val w = m.measure(name) + 12 * u
            val h = m.lineHeight + 6 * u
            val x = if (vertical) a.x - w / 2 else 0f
            texts.add(BoxShape(x, a.y - h / 2, w, h, Fill.ACCENT, listOf(name), color = l))
        }

        for (c in commits) {
            val b = pos.getValue(c)
            c.parents.forEachIndexed { i, parent ->
                // cherry-pick: induk kedua hanya penanda asal, digambar putus-putus
                val dashed = c.picked && i == 1
                val a = pos.getValue(parent)
                val color = branches.indexOf(if (i == 0) c.branch else parent.branch)
                val points = if (parent.branch == c.branch) listOf(a, b)
                // pisah cabang belok di awal, merge belok di akhir
                else if ((i == 0) != vertical) listOf(a, Pt(a.x, b.y), b)
                else listOf(a, Pt(b.x, a.y), b)
                out.add(LineShape(points, color = color, dashed = dashed))
            }
        }

        for (c in commits) {
            val p = pos.getValue(c)
            val color = branches.indexOf(c.branch)
            when (c.type) {
                "HIGHLIGHT" -> out.add(BoxShape(p.x - r, p.y - r, 2 * r, 2 * r, Fill.SOLID, color = color, round = false))
                else -> out.add(CircleShape(p.x, p.y, r, Fill.SOLID, color))
            }
            if (c.type == "REVERSE") {
                val d = r * 0.6f
                out.add(LineShape(listOf(Pt(p.x - d, p.y - d), Pt(p.x + d, p.y + d))))
                out.add(LineShape(listOf(Pt(p.x - d, p.y + d), Pt(p.x + d, p.y - d))))
            }
            if (c.merge) out.add(CircleShape(p.x, p.y, r * 0.5f, Fill.HOLLOW, color))
            if (c.picked) out.add(CircleShape(p.x, p.y, r * 0.35f, Fill.HOLLOW, color))
            val label = m.wrap(c.label, if (vertical) 120 * u else step - 4 * u).take(1)
            if (vertical) {
                val w = m.width(label)
                texts.add(TextShape(p.x + r + 4 * u + w / 2, p.y, label, plate = true))
                if (c.tag.isNotEmpty()) texts.add(tag(m, c.tag, p.x + r + 4 * u, p.y - m.lineHeight - 8 * u))
            } else {
                texts.add(TextShape(p.x, p.y + r + m.lineHeight * 0.7f, label, plate = true))
                if (c.tag.isNotEmpty()) {
                    val w = m.measure(c.tag) + 8 * u
                    texts.add(tag(m, c.tag, p.x - w / 2, p.y - r - m.lineHeight - 6 * u))
                }
            }
        }
        return Scene(out + texts)
    }

    private fun tag(m: DiagramMetrics, text: String, x: Float, y: Float) =
        BoxShape(x, y, m.measure(text) + 8 * m.unit, m.lineHeight + 4 * m.unit, Fill.NOTE, listOf(text), round = false)

    companion object {
        private const val MAX_COMMITS = 300
        private val TOKEN = Regex("([A-Za-z]+)\\s*:\\s*(\"[^\"]*\"|[^\\s\"]+)|\"([^\"]*)\"|([^\\s\"]+)")
        private val TYPES = setOf("NORMAL", "REVERSE", "HIGHLIGHT")

        private class Args(val words: List<String>, val named: Map<String, String>)

        fun parse(text: String): GitGraph {
            val lines = Diagrams.mermaidLines(text)
            require(lines.isNotEmpty() && lines[0].second.startsWith("gitGraph")) { "Harus diawali gitGraph" }
            val direction = lines[0].second.removePrefix("gitGraph").trim().removeSuffix(":").trim()
            require(direction in listOf("", "LR", "TB")) { "Arah gitGraph hanya LR atau TB" }

            val order = LinkedHashMap<String, Int?>().apply { put("main", 0) }
            val heads = HashMap<String, Commit?>()
            val commits = ArrayList<Commit>()
            val ids = HashMap<String, Commit>()
            var current = "main"

            for ((n, line) in lines.drop(1)) {
                fun fail(why: String): Nothing = throw IllegalArgumentException("gitGraph baris $n: $why")
                val command = line.takeWhile { !it.isWhitespace() }
                val words = ArrayList<String>()
                val named = HashMap<String, String>()
                for (t in TOKEN.findAll(line.substring(command.length))) {
                    val (key, value, quoted, word) = t.destructured
                    when {
                        key.isNotEmpty() -> named[key] = value.removeSurrounding("\"")
                        word.isNotEmpty() -> words.add(word)
                        else -> words.add(quoted)
                    }
                }
                val args = Args(words, named)

                fun add(parents: List<Commit>, fallback: String, picked: Boolean = false) {
                    if (commits.size >= MAX_COMMITS) fail("terlalu banyak commit (maks $MAX_COMMITS)")
                    val id = args.named["id"].takeUnless { picked }
                    val type = args.named["type"] ?: "NORMAL"
                    if (type !in TYPES) fail("type harus NORMAL, REVERSE, atau HIGHLIGHT")
                    var auto = commits.size
                    var own = id ?: "c$auto"
                    if (id != null && id in ids) fail("id \"$id\" sudah dipakai")
                    while (own in ids) own = "c${++auto}"
                    val label = args.named["msg"] ?: id ?: args.words.firstOrNull().takeIf { command == "commit" } ?: fallback
                    val c = Commit(own, current, parents, args.named["tag"] ?: "", type, label.ifEmpty { own }, picked)
                    commits.add(c)
                    ids[own] = c
                    heads[current] = c
                }

                when (command) {
                    "commit" -> add(listOfNotNull(heads[current]), "")
                    "branch" -> {
                        val name = args.words.firstOrNull() ?: fail("nama cabang kosong")
                        if (name in order) fail("cabang \"$name\" sudah ada")
                        if (order.size >= 24) fail("terlalu banyak cabang")
                        order[name] = args.named["order"]?.let { it.toIntOrNull() ?: fail("order harus angka") }
                        heads[name] = heads[current]
                        current = name
                    }
                    "checkout", "switch" -> {
                        val name = args.words.firstOrNull() ?: fail("nama cabang kosong")
                        if (name !in order) fail("cabang \"$name\" belum dibuat")
                        current = name
                    }
                    "merge" -> {
                        val name = args.words.firstOrNull() ?: fail("nama cabang kosong")
                        if (name !in order) fail("cabang \"$name\" belum dibuat")
                        if (name == current) fail("tidak bisa merge cabang ke dirinya sendiri")
                        val other = heads[name] ?: fail("cabang \"$name\" belum punya commit")
                        val mine = heads[current]
                        if (mine === other) fail("kedua cabang sudah sama")
                        add(listOfNotNull(mine, other), "")
                    }
                    "cherry-pick" -> {
                        val id = args.named["id"] ?: fail("cherry-pick butuh id: \"…\"")
                        val source = ids[id] ?: fail("commit \"$id\" tidak ada")
                        if (source.branch == current) fail("commit \"$id\" sudah ada di cabang ini")
                        val mine = heads[current] ?: fail("cabang ini belum punya commit")
                        add(listOf(mine, source), "pick $id", picked = true)
                    }
                    else -> fail("perintah \"$command\" tidak dikenali")
                }
            }
            require(commits.isNotEmpty()) { "gitGraph belum punya commit" }
            // tanpa order tampil sesuai urutan dibuat, lalu yang punya order
            val rest = order.keys.drop(1)
            val branches = listOf("main") + rest.filter { order[it] == null } +
                rest.filter { order[it] != null }.sortedBy { order[it] }
            return GitGraph(direction == "TB", branches, commits)
        }
    }
}
