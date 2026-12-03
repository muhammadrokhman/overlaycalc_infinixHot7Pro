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
    val favorite: Boolean
)

class VaultUnavailableException(message: String, cause: Throwable? = null) : Exception(message, cause)

class VaultClient(context: Context) {
    companion object {
        const val AUTHORITY = "com.emrobinso.overlaycalc.vault"
        val BASE: Uri = Uri.parse("content://$AUTHORITY/files")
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
     * Daftar file. type: image|video|audio|doc|other. sort: name|size|added|modified|source (+ "_desc").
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
        val out = ArrayList<VaultFile>()
        val c = try {
            cr.query(b.build(), null, null, null, null)
        } catch (e: SecurityException) {
            throw VaultUnavailableException("Tanda tangan aplikasi berbeda dengan Overlay Calc (lihat KEYSTORE.md)", e)
        } catch (e: Exception) {
            throw VaultUnavailableException("Provider Brankas tidak dapat dijangkau", e)
        } ?: throw VaultUnavailableException("Overlay Calc belum terpasang atau <queries> belum ada")
        c.use {
            fun s(n: String): String = it.getString(it.getColumnIndexOrThrow(n)) ?: ""
            fun l(n: String): Long = it.getLong(it.getColumnIndexOrThrow(n))
            while (it.moveToNext()) {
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
                        favorite = l("favorite") == 1L
                    )
                )
            }
        }
        return out
    }

    // ---------- baca ----------

    fun openInputStream(uri: Uri): InputStream? = cr.openInputStream(uri)

    /** File descriptor yang bisa di-seek (untuk pemutar video, editor besar). mode: "r", "rw". */
    fun openFd(uri: Uri, mode: String = "r"): ParcelFileDescriptor? = cr.openFileDescriptor(uri, mode)

    fun readBytes(uri: Uri): ByteArray? = cr.openInputStream(uri)?.use { it.readBytes() }

    /** Thumbnail gambar/video dengan sisi terpanjang sekitar [sizePx]. */
    fun loadThumbnail(uri: Uri, sizePx: Int): Bitmap? {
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
