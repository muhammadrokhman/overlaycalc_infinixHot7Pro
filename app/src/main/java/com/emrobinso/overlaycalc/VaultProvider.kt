package com.emrobinso.overlaycalc

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.webkit.MimeTypeMap
import java.io.File
import java.io.FileNotFoundException
import java.util.Locale

/**
 * API brankas untuk aplikasi lain (khusus aplikasi dengan tanda tangan yang sama).
 *
 *   content://<applicationId>.vault/files            daftar (query), tambah (insert)
 *   content://<applicationId>.vault/files/<path>     baca/tulis (openFile), ganti nama (update), hapus (delete)
 *
 * Parameter query pada URI daftar: source, q, type (image|video|audio|doc|other),
 * sort (name|size|added|modified|source, tambah _desc), limit.
 */
class VaultProvider : ContentProvider() {

    companion object {
        val COLUMNS = arrayOf(
            "_id", "name", "rel_path", "size", "modified", "added_at", "source", "package", "mime", "uri",
            "tags", "collection", "favorite"
        )
        private val IMAGE = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic")
        private val VIDEO = setOf("mp4", "mkv", "3gp", "webm", "mov", "avi")
        private val AUDIO = setOf("mp3", "wav", "ogg", "m4a", "aac", "flac", "opus")
        private val DOC = setOf(
            "txt", "md", "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "csv", "rtf", "json", "xml", "html", "htm"
        )
    }

    private val handler = Handler(Looper.getMainLooper())

    override fun onCreate(): Boolean = true

    private fun authority(): String = "${context!!.packageName}.vault"

    private fun mimeOf(f: File): String {
        val ext = f.extension.lowercase(Locale.ROOT)
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }

    private fun uriOf(rel: String): Uri {
        val b = Uri.Builder().scheme("content").authority(authority()).appendPath("files")
        for (part in rel.split(File.separatorChar)) if (part.isNotEmpty()) b.appendPath(part)
        return b.build()
    }

    /** Ubah URI item menjadi File di dalam brankas; null jika di luar brankas. */
    private fun resolve(uri: Uri): File? {
        val segs = uri.pathSegments
        if (segs.size < 2 || segs[0] != "files") return null
        val root = Vault.dir(context!!).canonicalFile
        val f = File(root, segs.drop(1).joinToString(File.separator))
        val canon = try {
            f.canonicalFile
        } catch (e: Exception) {
            return null
        }
        val rp = root.path + File.separator
        if (!canon.path.startsWith(rp)) return null
        return canon
    }

    private fun relC(f: File): String = f.relativeTo(Vault.dir(context!!).canonicalFile).path

    private fun isList(uri: Uri): Boolean = uri.pathSegments.size == 1 && uri.pathSegments[0] == "files"

    private fun typeOf(f: File): String {
        val ext = f.extension.lowercase(Locale.ROOT)
        return when {
            ext in IMAGE -> "image"
            ext in VIDEO -> "video"
            ext in AUDIO -> "audio"
            ext in DOC -> "doc"
            else -> "other"
        }
    }

    override fun getType(uri: Uri): String? {
        if (isList(uri)) return "vnd.android.cursor.dir/vnd.emrobinso.vaultfile"
        val f = resolve(uri) ?: return null
        return mimeOf(f)
    }

    override fun query(
        uri: Uri, projection: Array<String>?, selection: String?,
        selectionArgs: Array<String>?, sortOrder: String?
    ): Cursor? {
        val ctx = context ?: return null
        val cols = projection ?: COLUMNS
        val c = MatrixCursor(cols)
        var list = Vault.listAll(ctx)
        if (!isList(uri)) {
            val f = resolve(uri) ?: return c
            list = list.filter { it.file.canonicalPath == f.path }
        } else {
            val src = uri.getQueryParameter("source")
            val q = uri.getQueryParameter("q")?.lowercase(Locale.ROOT)
            val type = uri.getQueryParameter("type")
            if (src != null) list = list.filter { it.source == src }
            if (!q.isNullOrEmpty()) {
                list = list.filter { it.file.name.lowercase(Locale.ROOT).contains(q) }
            }
            if (type != null) list = list.filter { typeOf(it.file) == type }
            val tag = uri.getQueryParameter("tag")?.lowercase(Locale.ROOT)
            if (!tag.isNullOrEmpty()) list = list.filter { tag in it.tags }
            val coll = uri.getQueryParameter("collection")
            if (coll != null) list = list.filter { it.coll == coll }
            if (uri.getQueryParameter("favorite") == "1") list = list.filter { it.fav }
            val sort = uri.getQueryParameter("sort") ?: "added_desc"
            val desc = sort.endsWith("_desc")
            val key = sort.removeSuffix("_desc")
            var sorted = when (key) {
                "name" -> list.sortedBy { it.file.name.lowercase(Locale.ROOT) }
                "size" -> list.sortedBy { it.size }
                "modified" -> list.sortedBy { it.mtime }
                "source" -> list.sortedBy { it.source.lowercase(Locale.ROOT) }
                else -> list.sortedBy { it.addedAt }
            }
            if (desc) sorted = sorted.reversed()
            val limit = uri.getQueryParameter("limit")?.toIntOrNull()
            list = if (limit != null && limit > 0) sorted.take(limit) else sorted
        }
        for (e in list) {
            val row = ArrayList<Any?>()
            for (col in cols) {
                row.add(
                    when (col) {
                        "_id" -> e.rel.hashCode().toLong() and 0xFFFFFFFFL
                        "name" -> e.file.name
                        "rel_path" -> e.rel
                        "size" -> e.size
                        "modified" -> e.mtime
                        "added_at" -> e.addedAt
                        "source" -> e.source
                        "package" -> e.pkg
                        "mime" -> mimeOf(e.file)
                        "uri" -> uriOf(e.rel).toString()
                        "tags" -> e.tags.joinToString(",")
                        "collection" -> e.coll
                        "favorite" -> if (e.fav) 1 else 0
                        else -> null
                    }
                )
            }
            c.addRow(row)
        }
        c.setNotificationUri(ctx.contentResolver, uriOf("").buildUpon().build())
        return c
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        val ctx = context ?: return null
        val f = resolve(uri) ?: throw FileNotFoundException("Di luar brankas")
        if (!f.isFile) throw FileNotFoundException("Tidak ditemukan")
        val bits = ParcelFileDescriptor.parseMode(mode)
        val writable = mode.contains('w')
        if (!writable) return ParcelFileDescriptor.open(f, bits)
        val rel = relC(f)
        return ParcelFileDescriptor.open(f, bits, handler) {
            ctx.contentResolver.notifyChange(uriOf(rel), null)
            ctx.contentResolver.notifyChange(Uri.parse("content://${authority()}/files"), null)
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? {
        val ctx = context ?: return null
        if (!isList(uri) || values == null) return null
        val name = Vault.sanitize(values.getAsString("name") ?: return null)
        val callerPkg = callingPackage ?: ""
        var label = values.getAsString("source") ?: ""
        if (label.isEmpty() && callerPkg.isNotEmpty()) {
            label = try {
                val pm = ctx.packageManager
                pm.getApplicationLabel(pm.getApplicationInfo(callerPkg, 0)).toString()
            } catch (e: Exception) {
                callerPkg
            }
        }
        if (label.isEmpty()) label = Vault.NO_SOURCE
        val dst = FileOps.uniqueTarget(Vault.sourceDir(ctx, label), name)
        try {
            dst.createNewFile()
        } catch (e: Exception) {
            return null
        }
        val rel = Vault.relOf(ctx, dst)
        Vault.record(ctx, rel, label, values.getAsString("package") ?: callerPkg, System.currentTimeMillis())
        ctx.contentResolver.notifyChange(uri, null)
        return uriOf(rel)
    }

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?): Int {
        val ctx = context ?: return 0
        if (isList(uri)) return 0
        val f = resolve(uri) ?: return 0
        if (!f.isFile) return 0
        val rel = relC(f)
        val ok = f.delete()
        if (ok) {
            Vault.remove(ctx, listOf(rel))
            ctx.contentResolver.notifyChange(Uri.parse("content://${authority()}/files"), null)
        }
        return if (ok) 1 else 0
    }

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<String>?): Int {
        val ctx = context ?: return 0
        if (isList(uri) || values == null) return 0
        val f = resolve(uri) ?: return 0
        if (!f.isFile) return 0
        val rel0 = relC(f)
        var changed = 0
        if (values.containsKey("tags") || values.containsKey("collection") || values.containsKey("favorite")) {
            VaultMeta.update(ctx, listOf(rel0)) { a ->
                VaultMeta.Attr(
                    if (values.containsKey("tags")) VaultMeta.parseTags(values.getAsString("tags") ?: "") else a.tags,
                    if (values.containsKey("collection")) (values.getAsString("collection") ?: "") else a.coll,
                    if (values.containsKey("favorite")) (values.getAsInteger("favorite") == 1) else a.fav
                )
            }
            ctx.contentResolver.notifyChange(Uri.parse("content://${authority()}/files"), null)
            changed = 1
        }
        val newName = values.getAsString("name") ?: return changed
        val dst = File(f.parentFile, Vault.sanitize(newName))
        if (dst.exists()) return changed
        val old = relC(f)
        if (!f.renameTo(dst)) return changed
        Vault.rename(ctx, old, relC(dst))
        ctx.contentResolver.notifyChange(Uri.parse("content://${authority()}/files"), null)
        return 1
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val ctx = context ?: return null
        if (method != "info") return null
        val all = Vault.listAll(ctx)
        val b = Bundle()
        b.putInt("count", all.size)
        b.putLong("total_size", all.sumOf { it.size })
        b.putInt("version", 1)
        return b
    }
}
