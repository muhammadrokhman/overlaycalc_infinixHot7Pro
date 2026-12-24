package com.emrobinso.overlaycalc

import java.io.File
import java.nio.file.Files

/**
 * Batas folder yang boleh dibaca HP lain lewat Sinkron. Murni java.io supaya bisa diuji di JVM.
 *
 * [base] adalah akar path relatif yang dikirim ke HP lain, [root] folder yang dibagikan
 * (sama dengan [base] atau berada di dalamnya). Jika [root] di dalam Brankas, [base] = Brankas
 * sehingga path relatif (dan atribut tag/koleksi) tetap sama seperti saat seluruh Brankas dibagikan.
 */
class ShareScope(root: File, vault: File, private val privateDir: File?) {
    val root: File = root.canonicalFile
    private val vaultC: File = vault.canonicalFile
    val inVault: Boolean = isWithin(this.root, vaultC)
    val base: File = if (inVault) vaultC else this.root

    /** Data privat aplikasi di luar Brankas (token, indeks) tidak pernah boleh dibagikan. */
    private fun isPrivate(f: File): Boolean {
        val p = privateDir?.canonicalFile ?: return false
        return isWithin(f, p) && !isWithin(f, vaultC)
    }

    val valid: Boolean get() = root.isDirectory && !isPrivate(root)

    private fun hiddenBelowRoot(f: File): Boolean {
        if (inVault) return false
        return f.path.removePrefix(root.path).split(File.separator).any { it.startsWith(".") }
    }

    /** File biasa di dalam folder yang dibagikan, atau null. */
    fun resolve(rel: String): File? {
        if (!valid || rel.isEmpty() || rel.length > 600 || rel.indexOf('\u0000') >= 0) return null
        return try {
            val f = File(base, rel)
            val c = f.canonicalFile
            if (c == root || !isWithin(c, root) || !c.isFile || isLink(f) || isPrivate(c) || hiddenBelowRoot(c)) null else c
        } catch (e: Exception) {
            null
        }
    }

    /** File di dalam folder (rekursif), tanpa mengikuti tautan simbolik; paling banyak [limit]. */
    fun walk(limit: Int): List<File> {
        val out = ArrayList<File>()
        if (!valid) return out
        val queue = ArrayDeque<File>()
        queue.add(root)
        while (queue.isNotEmpty() && out.size < limit) {
            val kids = queue.removeFirst().listFiles() ?: continue
            for (k in kids) {
                if (isLink(k) || isPrivate(k) || (!inVault && k.name.startsWith("."))) continue
                if (k.isDirectory) {
                    queue.add(k)
                } else if (k.isFile) {
                    out.add(k)
                    if (out.size >= limit) break
                }
            }
        }
        return out
    }

    fun relOf(f: File): String = f.path.removePrefix(base.path + File.separator)

    companion object {
        fun isWithin(child: File, parent: File): Boolean =
            child.path == parent.path || child.path.startsWith(parent.path + File.separator)

        private fun isLink(f: File): Boolean = try {
            Files.isSymbolicLink(f.toPath())
        } catch (e: Exception) {
            false
        }
    }
}
