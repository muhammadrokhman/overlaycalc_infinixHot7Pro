package com.emrobinso.overlaycalc

import android.content.Context
import java.io.File

/** Atribut tambahan file brankas: tag, koleksi, favorit. Disimpan di filesDir/brankas.meta (TSV). */
object VaultMeta {
    class Attr(val tags: List<String>, val coll: String, val fav: Boolean)

    private fun file(ctx: Context): File = File(ctx.filesDir, "brankas.meta")

    private fun clean(s: String): String = s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim()

    fun parseTags(raw: String): List<String> =
        raw.split(',', ' ', ';', '\n', '\t')
            .map { clean(it).trimStart('#').lowercase() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(12)

    @Synchronized
    fun read(ctx: Context): MutableMap<String, Attr> {
        val m = LinkedHashMap<String, Attr>()
        val f = file(ctx)
        if (!f.exists()) return m
        try {
            for (line in f.readLines()) {
                val p = line.split("\t")
                if (p.size >= 4) {
                    m[p[0]] = Attr(p[1].split(',').filter { it.isNotEmpty() }, p[2], p[3] == "1")
                }
            }
        } catch (e: Exception) {
        }
        return m
    }

    @Synchronized
    private fun write(ctx: Context, m: Map<String, Attr>) {
        try {
            val sb = StringBuilder()
            for ((k, a) in m) {
                if (a.tags.isEmpty() && a.coll.isEmpty() && !a.fav) continue
                sb.append(k).append('\t').append(a.tags.joinToString(",")).append('\t')
                    .append(a.coll).append('\t').append(if (a.fav) "1" else "0").append('\n')
            }
            file(ctx).writeText(sb.toString())
        } catch (e: Exception) {
        }
    }

    @Synchronized
    fun update(ctx: Context, rels: Collection<String>, change: (Attr) -> Attr) {
        val m = read(ctx)
        for (r in rels) {
            val cur = m[r] ?: Attr(emptyList(), "", false)
            m[r] = change(cur)
        }
        write(ctx, m)
    }

    @Synchronized
    fun get(ctx: Context, rel: String): Attr? = read(ctx)[rel]

    @Synchronized
    fun put(ctx: Context, rel: String, a: Attr?) {
        val m = read(ctx)
        if (a == null) m.remove(rel) else m[rel] = Attr(a.tags, clean(a.coll), a.fav)
        write(ctx, m)
    }

    @Synchronized
    fun remove(ctx: Context, rels: Collection<String>) {
        val m = read(ctx)
        var ch = false
        for (r in rels) if (m.remove(r) != null) ch = true
        if (ch) write(ctx, m)
    }

    @Synchronized
    fun rename(ctx: Context, oldRel: String, newRel: String) {
        val m = read(ctx)
        val a = m.remove(oldRel) ?: return
        m[newRel] = a
        write(ctx, m)
    }
}
