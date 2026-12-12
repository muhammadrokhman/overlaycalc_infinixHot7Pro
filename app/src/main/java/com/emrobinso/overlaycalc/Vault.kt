package com.emrobinso.overlaycalc

import android.content.Context
import java.io.File

/**
 * Brankas = memori internal aplikasi (filesDir/brankas).
 * File yang dibagikan dari aplikasi lain disimpan di Dibagikan/<nama aplikasi>/ dan dicatat
 * di indeks (nama aplikasi, paket, waktu ditambahkan), sehingga atribut sumber tetap terbaca
 * walaupun file dipindah lewat tab File.
 */
object Vault {
    const val SHARED_DIR = "Dibagikan"
    const val NO_SOURCE = "Tanpa sumber"

    class Meta(val label: String, val pkg: String, val addedAt: Long)

    class Entry(
        val file: File,
        val rel: String,
        val size: Long,
        val mtime: Long,
        val source: String,
        val pkg: String,
        val addedAt: Long,
        val tags: List<String> = emptyList(),
        val coll: String = "",
        val fav: Boolean = false
    )

    fun dir(ctx: Context): File {
        val d = File(ctx.filesDir, "brankas")
        d.mkdirs()
        return d
    }

    private fun indexFile(ctx: Context): File = File(ctx.filesDir, "brankas.index")

    fun sanitize(name: String): String {
        val sb = StringBuilder()
        for (ch in name) {
            sb.append(if (ch < ' ' || ch in "/\\:*?\"<>|") '_' else ch)
        }
        var s = sb.toString().trim().trimStart('.')
        if (s.isEmpty()) s = "berkas"
        if (s.length > 120) s = s.substring(0, 120)
        return s
    }

    private fun clean(s: String): String = s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ')

    @Synchronized
    fun readIndex(ctx: Context): MutableMap<String, Meta> {
        val map = LinkedHashMap<String, Meta>()
        val f = indexFile(ctx)
        if (!f.exists()) return map
        try {
            for (line in f.readLines()) {
                val parts = line.split("\t")
                if (parts.size >= 4) {
                    map[parts[0]] = Meta(parts[1], parts[2], parts[3].toLongOrNull() ?: 0L)
                }
            }
        } catch (e: Exception) {
        }
        return map
    }

    @Synchronized
    private fun writeIndex(ctx: Context, map: Map<String, Meta>) {
        try {
            val sb = StringBuilder()
            for ((k, v) in map) {
                sb.append(k).append('\t').append(v.label).append('\t').append(v.pkg).append('\t')
                    .append(v.addedAt).append('\n')
            }
            indexFile(ctx).writeText(sb.toString())
        } catch (e: Exception) {
        }
    }

    @Synchronized
    fun record(ctx: Context, rel: String, label: String, pkg: String, addedAt: Long) {
        val m = readIndex(ctx)
        m[clean(rel)] = Meta(clean(label), clean(pkg), addedAt)
        writeIndex(ctx, m)
    }

    @Synchronized
    fun remove(ctx: Context, rels: Collection<String>) {
        val m = readIndex(ctx)
        var changed = false
        for (r in rels) {
            if (m.remove(r) != null) changed = true
        }
        if (changed) writeIndex(ctx, m)
        VaultMeta.remove(ctx, rels)
        VaultThumbs.purgeAll(ctx, rels)
    }

    @Synchronized
    fun rename(ctx: Context, oldRel: String, newRel: String) {
        val m = readIndex(ctx)
        val meta = m.remove(oldRel)
        if (meta != null) {
            m[clean(newRel)] = meta
            writeIndex(ctx, m)
        }
        VaultMeta.rename(ctx, oldRel, newRel)
        VaultThumbs.purge(ctx, oldRel)
    }

    /** Folder tujuan untuk file yang dibagikan dari aplikasi [label]. */
    fun sourceDir(ctx: Context, label: String): File {
        val d = File(File(dir(ctx), SHARED_DIR), sanitize(label))
        d.mkdirs()
        return d
    }

    fun relOf(ctx: Context, f: File): String = f.relativeTo(dir(ctx)).path

    /** Semua file (rekursif) di brankas beserta atribut sumbernya. */
    fun listAll(ctx: Context): List<Entry> {
        val root = dir(ctx)
        val index = readIndex(ctx)
        val metas = VaultMeta.read(ctx)
        val out = ArrayList<Entry>()
        fun walk(d: File) {
            val kids = d.listFiles() ?: return
            for (k in kids) {
                if (FileOps.isSymlink(k)) continue
                if (k.isDirectory) {
                    walk(k)
                } else {
                    val rel = k.relativeTo(root).path
                    val meta = index[rel]
                    val at = metas[rel]
                    var source = meta?.label ?: ""
                    if (source.isEmpty()) {
                        val parts = rel.split(File.separator)
                        source = if (parts.size >= 3 && parts[0] == SHARED_DIR) parts[1] else NO_SOURCE
                    }
                    out.add(
                        Entry(
                            k, rel, k.length(), k.lastModified(), source,
                            meta?.pkg ?: "", meta?.addedAt ?: k.lastModified(),
                            at?.tags ?: emptyList(), at?.coll ?: "", at?.fav ?: false
                        )
                    )
                }
            }
        }
        walk(root)
        return out
    }
}
