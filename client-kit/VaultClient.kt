// Salin ke aplikasi klien dan ganti package di bawah.
// Tidak ada dependensi selain AndroidX/Kotlin standar. Semua fungsi I/O harus dipanggil di thread background.
package com.example.client

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.database.ContentObserver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.util.LruCache
import android.util.Size
import java.io.InputStream
import java.io.OutputStream

/** Satu file di Brankas. */
data class VaultFile(
    val uri: Uri,
    val name: String,
    val relPath: String,
    val mime: String,
    val size: Long,
    val modified: Long,
    val addedAt: Long,
    val source: String,
    val sourcePackage: String,
    val tags: List<String>,
    val collection: String,
    val favorite: Boolean,
    /** image | video | audio | doc | other (kosong bila Overlay Calc masih versi lama). */
    val type: String = "",
    /** URI thumbnail JPEG siap baca (gambar, video, sampul audio); null bila tidak tersedia. */
    val thumbUri: Uri? = null
)

/** Kriteria tampilan: filter, urutan, dan halaman. page dimulai dari 0. pageSize 0 = semua. */
data class VaultQuery(
    val type: String? = null,
    val source: String? = null,
    val search: String? = null,
    val tag: String? = null,
    val collection: String? = null,
    /** Filter bulan penambahan, format "yyyy-MM" (untuk tampilan folder Bulan). */
    val month: String? = null,
    val favoriteOnly: Boolean = false,
    /** name|size|added|modified|source|type (+ "_desc"). */
    val sort: String = "added_desc",
    /** Favorit tampil paling atas (seperti di Brankas). */
    val favoritesFirst: Boolean = false,
    val page: Int = 0,
    val pageSize: Int = 50
)

/** Satu halaman hasil. [total] = jumlah semua hasil sesudah filter (bukan hanya halaman ini). */
data class VaultPage(val items: List<VaultFile>, val total: Int, val page: Int, val pageSize: Int) {
    val pageCount: Int get() = if (pageSize <= 0) 1 else maxOf(1, (total + pageSize - 1) / pageSize)
}

/** Nilai untuk chip filter / folder virtual beserta jumlahnya. */
data class VaultFacets(
    val sources: Map<String, Int>,
    val collections: Map<String, Int>,
    val tags: Map<String, Int>,
    val types: Map<String, Int>,
    /** Kunci "yyyy-MM", terbaru dulu. */
    val months: Map<String, Int>,
    val favoriteCount: Int,
    val count: Int
)

class VaultUnavailableException(message: String, cause: Throwable? = null) : Exception(message, cause)

class VaultClient(context: Context) {
    companion object {
        const val AUTHORITY = "com.emrobinso.overlaycalc.vault"
        val BASE: Uri = Uri.parse("content://$AUTHORITY/files")
        private val thumbCache = object : LruCache<String, Bitmap>(8 * 1024) {
            override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
        }
    }

    private val ctx = context.applicationContext
    private val cr: ContentResolver = ctx.contentResolver

    /** True jika Overlay Calc terpasang dan provider dapat dijangkau. */
    fun isAvailable(): Boolean = try {
        cr.call(BASE, "info", null, null) != null
    } catch (e: Exception) {
        false
    }

    /** Ringkasan: jumlah file dan total ukuran. Null jika tidak tersedia. */
    fun info(): Pair<Int, Long>? = try {
        cr.call(BASE, "info", null, null)?.let { Pair(it.getInt("count"), it.getLong("total_size")) }
    } catch (e: Exception) {
        null
    }

    /**
     * Daftar file (tanpa paginasi). type: image|video|audio|doc|other. sort: name|size|added|modified|source|type (+ "_desc").
     * Untuk daftar besar pakai [page].
     * @throws VaultUnavailableException jika provider tidak ada atau tanda tangan tidak cocok.
     */
    fun list(
        type: String? = null,
        source: String? = null,
        query: String? = null,
        tag: String? = null,
        collection: String? = null,
        favoriteOnly: Boolean = false,
        sort: String = "added_desc",
        limit: Int? = null
    ): List<VaultFile> {
        val b = BASE.buildUpon().appendQueryParameter("sort", sort)
        if (type != null) b.appendQueryParameter("type", type)
        if (source != null) b.appendQueryParameter("source", source)
        if (!query.isNullOrEmpty()) b.appendQueryParameter("q", query)
        if (tag != null) b.appendQueryParameter("tag", tag)
        if (collection != null) b.appendQueryParameter("collection", collection)
        if (favoriteOnly) b.appendQueryParameter("favorite", "1")
        if (limit != null) b.appendQueryParameter("limit", limit.toString())
        return runQuery(b.build()).first
    }

    /** Satu halaman hasil sesuai [q] (paginasi di sisi provider, hemat memori untuk Brankas besar). */
    fun page(q: VaultQuery): VaultPage {
        val b = BASE.buildUpon().appendQueryParameter("sort", q.sort)
        if (q.type != null) b.appendQueryParameter("type", q.type)
        if (q.source != null) b.appendQueryParameter("source", q.source)
        if (!q.search.isNullOrEmpty()) b.appendQueryParameter("q", q.search)
        if (q.tag != null) b.appendQueryParameter("tag", q.tag)
        if (q.collection != null) b.appendQueryParameter("collection", q.collection)
        if (q.month != null) b.appendQueryParameter("month", q.month)
        if (q.favoriteOnly) b.appendQueryParameter("favorite", "1")
        if (q.favoritesFirst) b.appendQueryParameter("favorites_first", "1")
        if (q.pageSize > 0) {
            b.appendQueryParameter("limit", q.pageSize.toString())
            b.appendQueryParameter("offset", (q.page.coerceAtLeast(0) * q.pageSize).toString())
        }
        val r = runQuery(b.build())
        return VaultPage(r.first, r.second, q.page, q.pageSize)
    }

    /** Nilai filter dan jumlahnya (sumber, koleksi, tag, tipe, bulan) untuk membuat chip atau folder virtual. */
    fun facets(): VaultFacets? {
        val r = try {
            cr.call(BASE, "facets", null, null)
        } catch (e: Exception) {
            null
        } ?: return null
        fun m(prefix: String): Map<String, Int> {
            val names = r.getStringArray(prefix + "_names") ?: return emptyMap()
            val counts = r.getIntArray(prefix + "_counts") ?: return emptyMap()
            val out = LinkedHashMap<String, Int>()
            for (i in names.indices) out[names[i]] = counts.getOrElse(i) { 0 }
            return out
        }
        return VaultFacets(
            m("source"), m("collection"), m("tag"), m("type"), m("month"),
            r.getInt("favorite_count"), r.getInt("count")
        )
    }

    private fun runQuery(uri: Uri): Pair<List<VaultFile>, Int> {
        val out = ArrayList<VaultFile>()
        val c = try {
            cr.query(uri, null, null, null, null)
        } catch (e: SecurityException) {
            throw VaultUnavailableException("Tanda tangan aplikasi berbeda dengan Overlay Calc (lihat KEYSTORE.md)", e)
        } catch (e: Exception) {
            throw VaultUnavailableException("Provider Brankas tidak dapat dijangkau", e)
        } ?: throw VaultUnavailableException("Overlay Calc belum terpasang atau <queries> belum ada")
        var total = -1
        c.use {
            total = it.extras?.getInt("total", -1) ?: -1
            fun s(n: String): String {
                val i = it.getColumnIndex(n)
                return if (i < 0) "" else (it.getString(i) ?: "")
            }
            fun l(n: String): Long {
                val i = it.getColumnIndex(n)
                return if (i < 0) 0L else it.getLong(i)
            }
            while (it.moveToNext()) {
                val th = s("thumb_uri")
                out.add(
                    VaultFile(
                        uri = Uri.parse(s("uri")),
                        name = s("name"),
                        relPath = s("rel_path"),
                        mime = s("mime"),
                        size = l("size"),
                        modified = l("modified"),
                        addedAt = l("added_at"),
                        source = s("source"),
                        sourcePackage = s("package"),
                        tags = s("tags").split(',').filter { t -> t.isNotEmpty() },
                        collection = s("collection"),
                        favorite = l("favorite") == 1L,
                        type = s("type"),
                        thumbUri = if (th.isEmpty()) null else Uri.parse(th)
                    )
                )
            }
        }
        return Pair(out, if (total >= 0) total else out.size)
    }

    // ---------- baca ----------

    fun openInputStream(uri: Uri): InputStream? = cr.openInputStream(uri)

    /** File descriptor yang bisa di-seek (untuk pemutar video, editor besar). mode: "r", "rw". */
    fun openFd(uri: Uri, mode: String = "r"): ParcelFileDescriptor? = cr.openFileDescriptor(uri, mode)

    fun readBytes(uri: Uri): ByteArray? = cr.openInputStream(uri)?.use { it.readBytes() }

    /** URI thumbnail milik URI file Brankas (".../files/x" menjadi ".../thumb/x"). */
    fun thumbUriFor(uri: Uri, sizePx: Int = 256): Uri? {
        val segs = uri.pathSegments
        if (segs.size < 2 || segs[0] != "files") return null
        val b = Uri.Builder().scheme("content").authority(AUTHORITY).appendPath("thumb")
        for (x in segs.drop(1)) b.appendPath(x)
        b.appendQueryParameter("size", sizePx.toString())
        return b.build()
    }

    /**
     * Thumbnail gambar, video, atau sampul audio dengan sisi terpanjang sekitar [sizePx].
     * Memakai thumbnail yang dibuat dan disimpan oleh Brankas; bila tidak ada, jatuh ke cara lain.
     * Panggil di thread background. Hasil tidak di-cache; untuk daftar pakai [thumbnailCached].
     */
    fun loadThumbnail(uri: Uri, sizePx: Int): Bitmap? {
        val tu = thumbUriFor(uri, sizePx)
        if (tu != null) {
            try {
                val b = cr.openInputStream(tu)?.use { BitmapFactory.decodeStream(it) }
                if (b != null) return b
            } catch (e: Exception) {
                // lanjut ke cara lain
            }
        }
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                return cr.loadThumbnail(uri, Size(sizePx, sizePx), null)
            } catch (e: Exception) {
                // lanjut ke cara manual
            }
        }
        return try {
            val o1 = BitmapFactory.Options()
            o1.inJustDecodeBounds = true
            cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o1) }
            var sample = 1
            while (o1.outWidth / (sample * 2) >= sizePx && o1.outHeight / (sample * 2) >= sizePx) sample *= 2
            val o2 = BitmapFactory.Options()
            o2.inSampleSize = sample
            cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o2) }
        } catch (e: Exception) {
            null
        }
    }

    /** Seperti [loadThumbnail] tetapi dengan cache LRU memori (kunci: uri + waktu ubah + ukuran). Thread background. */
    fun thumbnailCached(file: VaultFile, sizePx: Int = 256): Bitmap? {
        val key = "${file.uri}|${file.modified}|$sizePx"
        thumbCache.get(key)?.let { return it }
        val b = loadThumbnail(file.uri, sizePx) ?: return null
        thumbCache.put(key, b)
        return b
    }

    // ---------- tulis ----------

    /** Timpa isi file. Contoh: overwrite(uri) { out -> bitmap.compress(JPEG, 92, out) } */
    fun overwrite(uri: Uri, writer: (OutputStream) -> Unit): Boolean = try {
        cr.openOutputStream(uri, "wt")?.use { writer(it) } != null
    } catch (e: Exception) {
        false
    }

    /** Buat file baru di Brankas lalu isi. Mengembalikan URI file baru atau null. */
    fun create(name: String, source: String? = null, writer: (OutputStream) -> Unit): Uri? {
        val v = ContentValues()
        v.put("name", name)
        if (source != null) v.put("source", source)
        val uri = cr.insert(BASE, v) ?: return null
        return if (overwrite(uri, writer)) uri else null
    }

    fun rename(uri: Uri, newName: String): Boolean {
        val v = ContentValues()
        v.put("name", newName)
        return cr.update(uri, v, null, null) > 0
    }

    /** Atur atribut. Parameter null = tidak diubah. */
    fun setAttributes(uri: Uri, tags: List<String>? = null, collection: String? = null, favorite: Boolean? = null): Boolean {
        val v = ContentValues()
        if (tags != null) v.put("tags", tags.joinToString(","))
        if (collection != null) v.put("collection", collection)
        if (favorite != null) v.put("favorite", if (favorite) 1 else 0)
        if (v.size() == 0) return false
        return cr.update(uri, v, null, null) > 0
    }

    fun delete(uri: Uri): Boolean = cr.delete(uri, null, null) > 0

    // ---------- pantau ----------

    /** Panggil [onChange] saat isi Brankas berubah. Kembalikan fungsi untuk berhenti memantau. */
    fun observe(onChange: () -> Unit): () -> Unit {
        val obs = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                onChange()
            }
        }
        cr.registerContentObserver(BASE, true, obs)
        return { cr.unregisterContentObserver(obs) }
    }
}
