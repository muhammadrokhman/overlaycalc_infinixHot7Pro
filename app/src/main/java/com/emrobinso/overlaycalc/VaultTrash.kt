package com.emrobinso.overlaycalc

import android.content.Context
import java.io.File
import java.io.RandomAccessFile
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Sampah brankas (disimpan 7 hari di luar folder brankas, jadi tidak terlihat oleh API)
 * dan penghapusan aman (timpa isi dengan data acak sebelum dihapus).
 */
object VaultTrash {
    const val KEEP_DAYS = 7

    class Item(
        val file: File, val origRel: String, val label: String, val pkg: String,
        val addedAt: Long, val deletedAt: Long, val attr: VaultMeta.Attr?
    )

    private fun dir(ctx: Context): File {
        val d = File(ctx.filesDir, "brankas_sampah")
        d.mkdirs()
        return d
    }

    private fun indexFile(ctx: Context): File = File(ctx.filesDir, "brankas_sampah.index")

    private fun clean(s: String): String = s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ')

    @Synchronized
    private fun readAll(ctx: Context): MutableList<Array<String>> {
        val out = ArrayList<Array<String>>()
        val f = indexFile(ctx)
        if (!f.exists()) return out
        try {
            for (line in f.readLines()) {
                val p = line.split("\t")
                if (p.size >= 9) out.add(p.toTypedArray())
            }
        } catch (e: Exception) {
        }
        return out
    }

    @Synchronized
    private fun writeAll(ctx: Context, rows: List<Array<String>>) {
        try {
            val sb = StringBuilder()
            for (r in rows) sb.append(r.joinToString("\t")).append('\n')
            indexFile(ctx).writeText(sb.toString())
        } catch (e: Exception) {
        }
    }

    @Synchronized
    fun list(ctx: Context): List<Item> {
        val d = dir(ctx)
        val out = ArrayList<Item>()
        for (r in readAll(ctx)) {
            val f = File(d, r[0])
            if (!f.isFile) continue
            val attr = VaultMeta.Attr(r[6].split(',').filter { it.isNotEmpty() }, r[7], r[8] == "1")
            out.add(Item(f, r[1], r[2], r[3], r[4].toLongOrNull() ?: 0L, r[5].toLongOrNull() ?: 0L, attr))
        }
        return out
    }

    /** Pindahkan file brankas ke sampah. */
    @Synchronized
    fun trash(ctx: Context, f: File, rel: String, label: String, pkg: String, addedAt: Long, attr: VaultMeta.Attr?): Boolean {
        val d = dir(ctx)
        val name = "${System.currentTimeMillis()}_${f.name}"
        val dst = FileOps.uniqueTarget(d, name)
        val ok = f.renameTo(dst) || try {
            f.copyTo(dst, true)
            f.delete()
        } catch (e: Exception) {
            false
        }
        if (!ok) return false
        VaultThumbs.purge(ctx, rel)
        val rows = readAll(ctx)
        rows.add(
            arrayOf(
                dst.name, clean(rel), clean(label), clean(pkg), addedAt.toString(),
                System.currentTimeMillis().toString(),
                (attr?.tags ?: emptyList()).joinToString(","), clean(attr?.coll ?: ""),
                if (attr?.fav == true) "1" else "0"
            )
        )
        writeAll(ctx, rows)
        return true
    }

    /** Kembalikan ke brankas. Mengembalikan rel baru atau null. */
    @Synchronized
    fun restore(ctx: Context, trashName: String): String? {
        val rows = readAll(ctx)
        val r = rows.firstOrNull { it[0] == trashName } ?: return null
        val src = File(dir(ctx), trashName)
        if (!src.isFile) return null
        val root = Vault.dir(ctx)
        val wanted = File(root, r[1])
        val parent = wanted.parentFile ?: root
        parent.mkdirs()
        val dst = FileOps.uniqueTarget(parent, wanted.name)
        val ok = src.renameTo(dst) || try {
            src.copyTo(dst, true)
            src.delete()
        } catch (e: Exception) {
            false
        }
        if (!ok) return null
        val rel = Vault.relOf(ctx, dst)
        Vault.record(ctx, rel, r[2], r[3], r[4].toLongOrNull() ?: System.currentTimeMillis())
        val attr = VaultMeta.Attr(r[6].split(',').filter { it.isNotEmpty() }, r[7], r[8] == "1")
        if (attr.tags.isNotEmpty() || attr.coll.isNotEmpty() || attr.fav) VaultMeta.put(ctx, rel, attr)
        rows.remove(r)
        writeAll(ctx, rows)
        return rel
    }

    /** Hapus permanen (aman) item sampah. */
    @Synchronized
    fun purge(ctx: Context, names: Collection<String>, cancel: AtomicBoolean?) {
        val rows = readAll(ctx)
        val d = dir(ctx)
        val it = rows.iterator()
        while (it.hasNext()) {
            val r = it.next()
            if (r[0] in names) {
                shred(File(d, r[0]), cancel)
                it.remove()
            }
        }
        writeAll(ctx, rows)
    }

    /** Hapus otomatis yang lebih dari [KEEP_DAYS] hari. */
    fun purgeExpired(ctx: Context) {
        val limit = System.currentTimeMillis() - KEEP_DAYS * 24L * 3600L * 1000L
        val old = list(ctx).filter { it.deletedAt in 1..limit }.map { it.file.name }
        if (old.isNotEmpty()) purge(ctx, old, null)
    }

    /** Timpa isi file dengan data acak lalu hapus. (Pada penyimpanan flash tidak ada jaminan mutlak.) */
    fun shred(f: File, cancel: AtomicBoolean?): Boolean {
        if (!f.exists()) return true
        try {
            if (f.isFile) {
                val len = f.length()
                if (len > 0) {
                    val rnd = SecureRandom()
                    val buf = ByteArray(64 * 1024)
                    RandomAccessFile(f, "rw").use { raf ->
                        var pos = 0L
                        while (pos < len) {
                            if (cancel != null && cancel.get()) throw Cancelled()
                            rnd.nextBytes(buf)
                            val n = minOf(buf.size.toLong(), len - pos).toInt()
                            raf.seek(pos)
                            raf.write(buf, 0, n)
                            pos += n
                        }
                        raf.fd.sync()
                        raf.setLength(0)
                    }
                }
            }
        } catch (c: Cancelled) {
            throw c
        } catch (e: Exception) {
        }
        return f.delete()
    }
}
