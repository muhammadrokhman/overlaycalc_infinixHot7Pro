package com.emrobinso.overlaycalc

import android.content.ContentProvider
import android.content.ContentValues
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Point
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
            "tags", "collection", "favorite", "type", "thumb_uri"
        )
        const val API_VERSION = 2
        private const val EXTRA_SIZE_KEY = "android.content.extra.SIZE"
        private val IMAGE = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic")
        private val VIDEO = setOf("mp4", "mkv", "3gp", "webm", "mov", "avi")
        private val AUDIO = setOf("mp3", "wav", "ogg", "m4a", "aac", "flac", "opus")
        private val DOC = setOf(
            "txt", "md", "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "csv", "rtf", "json", "xml", "html", "htm"
        )
    }

    private val handler = Handler(Looper.getMainLooper())

    /** Cursor dengan extras (total, offset, limit) untuk paginasi. */
    private class PagedCursor(cols: Array<String>) : MatrixCursor(cols) {
        var ex: Bundle = Bundle()
        override fun getExtras(): Bundle = ex
    }

    override fun onCreate(): Boolean = true

    private fun authority(): String = "${context!!.packageName}.vault"

    private fun mimeOf(f: File): String {
        val ext = f.extension.lowercase(Locale.ROOT)
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }

    private fun thumbUriOf(rel: String): Uri {
        val b = Uri.Builder().scheme("content").authority(authority()).appendPath("thumb")
        for (part in rel.split(File.separatorChar)) if (part.isNotEmpty()) b.appendPath(part)
        return b.build()
    }

    private fun uriOf(rel: String): Uri {
        val b = Uri.Builder().scheme("content").authority(authority()).appendPath("files")
        for (part in rel.split(File.separatorChar)) if (part.isNotEmpty()) b.appendPath(part)
        return b.build()
    }

    /** Ubah URI item menjadi File di dalam brankas; null jika di luar brankas. */
    private fun resolve(uri: Uri, prefix: String = "files"): File? {
        val segs = uri.pathSegments
        if (segs.size < 2 || segs[0] != prefix) return null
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
        val c = PagedCursor(cols)
        var list = Vault.listAll(ctx)
        var total = -1
        var offsetOut = 0
        var limitOut = 0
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
            val month = uri.getQueryParameter("month")
            if (!month.isNullOrEmpty()) {
                val fmt = java.text.SimpleDateFormat("yyyy-MM", Locale.US)
                list = list.filter { fmt.format(java.util.Date(it.addedAt)) == month }
            }
            if (uri.getQueryParameter("favorite") == "1") list = list.filter { it.fav }
            val sort = uri.getQueryParameter("sort") ?: "added_desc"
            val desc = sort.endsWith("_desc")
            val key = sort.removeSuffix("_desc")
            var sorted = when (key) {
                "name" -> list.sortedBy { it.file.name.lowercase(Locale.ROOT) }
                "size" -> list.sortedBy { it.size }
                "modified" -> list.sortedBy { it.mtime }
                "source" -> list.sortedWith(compareBy<Vault.Entry>({ it.source.lowercase(Locale.ROOT) }, { it.file.name.lowercase(Locale.ROOT) }))
                "type" -> list.sortedWith(compareBy<Vault.Entry>({ typeOf(it.file) }, { it.file.name.lowercase(Locale.ROOT) }))
                else -> list.sortedBy { it.addedAt }
            }
            if (desc) sorted = sorted.reversed()
            if (uri.getQueryParameter("favorites_first") == "1") {
                sorted = sorted.filter { it.fav } + sorted.filter { !it.fav }
            }
            total = sorted.size
            val offset = (uri.getQueryParameter("offset")?.toIntOrNull() ?: 0).coerceAtLeast(0)
            val limit = uri.getQueryParameter("limit")?.toIntOrNull()
            var page = if (offset > 0) sorted.drop(offset) else sorted
            if (limit != null && limit > 0) page = page.take(limit)
            offsetOut = offset
            limitOut = limit ?: 0
            list = page
        }
        c.ex = Bundle().apply {
            putInt("total", if (total >= 0) total else list.size)
            putInt("offset", offsetOut)
            putInt("limit", limitOut)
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
                        "type" -> typeOf(e.file)
                        "thumb_uri" -> if (VaultThumbs.supported(e.file)) thumbUriOf(e.rel).toString() else null
                        else -> null
                    }
                )
            }
            c.addRow(row)
        }
        c.setNotificationUri(ctx.contentResolver, uriOf("").buildUpon().build())
        return c
    }

    private fun thumbFor(uri: Uri, size: Int, prefix: String): File? {
        val ctx = context ?: return null
        val f = resolve(uri, prefix) ?: return null
        if (!f.isFile) return null
        return VaultThumbs.get(ctx, f, relC(f), size)
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        val ctx = context ?: return null
        if (uri.pathSegments.firstOrNull() == "thumb") {
            if (mode != "r") throw FileNotFoundException("Thumbnail hanya baca")
            val size = uri.getQueryParameter("size")?.toIntOrNull() ?: 256
            val t = thumbFor(uri, size, "thumb") ?: throw FileNotFoundException("Tanpa thumbnail")
            return ParcelFileDescriptor.open(t, ParcelFileDescriptor.MODE_READ_ONLY)
        }
        val f = resolve(uri) ?: throw FileNotFoundException("Di luar brankas")
        if (!f.isFile) throw FileNotFoundException("Tidak ditemukan")
        val bits = ParcelFileDescriptor.parseMode(mode)
        val writable = mode.contains('w')
        if (!writable) return ParcelFileDescriptor.open(f, bits)
        val rel = relC(f)
        return ParcelFileDescriptor.open(f, bits, handler) {
            VaultThumbs.purge(ctx, rel)
            ctx.contentResolver.notifyChange(uriOf(rel), null)
            ctx.contentResolver.notifyChange(Uri.parse("content://${authority()}/files"), null)
        }
    }

    @Suppress("DEPRECATION")
    override fun openTypedAssetFile(uri: Uri, mimeTypeFilter: String, opts: Bundle?): AssetFileDescriptor? {
        if (mimeTypeFilter.startsWith("image/")) {
            val first = uri.pathSegments.firstOrNull()
            if (first == "files" || first == "thumb") {
                val pt = try {
                    opts?.getParcelable<Point>(EXTRA_SIZE_KEY)
                } catch (e: Exception) {
                    null
                }
                val size = if (pt != null) maxOf(pt.x, pt.y) else (uri.getQueryParameter("size")?.toIntOrNull() ?: 256)
                val t = thumbFor(uri, size, first)
                if (t != null) {
                    return AssetFileDescriptor(
                        ParcelFileDescriptor.open(t, ParcelFileDescriptor.MODE_READ_ONLY), 0, AssetFileDescriptor.UNKNOWN_LENGTH
                    )
                }
            }
        }
        return super.openTypedAssetFile(uri, mimeTypeFilter, opts)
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

    private fun facet(b: Bundle, prefix: String, counts: Map<String, Int>) {
        val keys = counts.keys.toList()
        b.putStringArray(prefix + "_names", keys.toTypedArray())
        b.putIntArray(prefix + "_counts", IntArray(keys.size) { counts[keys[it]] ?: 0 })
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val ctx = context ?: return null
        val all = Vault.listAll(ctx)
        val b = Bundle()
        when (method) {
            "info" -> {
                b.putInt("count", all.size)
                b.putLong("total_size", all.sumOf { it.size })
                b.putInt("version", API_VERSION)
                b.putStringArray("features", arrayOf("thumb", "paging", "facets", "sort_type", "month"))
            }
            "facets" -> {
                val src = LinkedHashMap<String, Int>()
                val coll = LinkedHashMap<String, Int>()
                val tags = LinkedHashMap<String, Int>()
                val types = LinkedHashMap<String, Int>()
                val months = LinkedHashMap<String, Int>()
                val fmt = java.text.SimpleDateFormat("yyyy-MM", Locale.US)
                for (e in all) {
                    src[e.source] = (src[e.source] ?: 0) + 1
                    if (e.coll.isNotEmpty()) coll[e.coll] = (coll[e.coll] ?: 0) + 1
                    for (t in e.tags) tags[t] = (tags[t] ?: 0) + 1
                    val ty = typeOf(e.file)
                    types[ty] = (types[ty] ?: 0) + 1
                    val mo = fmt.format(java.util.Date(e.addedAt))
                    months[mo] = (months[mo] ?: 0) + 1
                }
                facet(b, "source", src.toSortedMap(compareBy<String> { it.lowercase(Locale.ROOT) }))
                facet(b, "collection", coll.toSortedMap(compareBy<String> { it.lowercase(Locale.ROOT) }))
                facet(b, "tag", tags.toSortedMap(compareBy<String> { it.lowercase(Locale.ROOT) }))
                facet(b, "type", types)
                facet(b, "month", months.toSortedMap(reverseOrder()))
                b.putInt("favorite_count", all.count { it.fav })
                b.putInt("count", all.size)
            }
            else -> return null
        }
        return b
    }
}
