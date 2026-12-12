package com.emrobinso.overlaycalc

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Locale

/**
 * Thumbnail JPEG untuk file Brankas (gambar, video, sampul audio) dengan cache di disk privat aplikasi.
 * Nama cache: <hash path>_<ukuran>_<hash ukuran+waktu ubah>.jpg, jadi otomatis usang bila file berubah.
 * Dihapus saat file dihapus, dipindah ke Sampah, diganti nama, atau ditulis ulang.
 */
object VaultThumbs {
    private val SIZES = intArrayOf(128, 256, 512)
    private val IMAGE = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic")
    private val VIDEO = setOf("mp4", "mkv", "3gp", "webm", "mov", "avi")
    private val AUDIO = setOf("mp3", "m4a", "aac", "flac", "ogg", "opus", "wav")

    fun supported(f: File): Boolean {
        val e = f.extension.lowercase(Locale.ROOT)
        return e in IMAGE || e in VIDEO || e in AUDIO
    }

    private fun dir(ctx: Context): File {
        val d = File(ctx.filesDir, "brankas_thumbs")
        if (!d.exists()) d.mkdirs()
        return d
    }

    private fun hash(s: String): String {
        val md = MessageDigest.getInstance("SHA-1").digest(s.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder()
        for (i in 0 until 8) sb.append(String.format("%02x", md[i]))
        return sb.toString()
    }

    private fun bucket(req: Int): Int {
        for (s in SIZES) if (req <= s) return s
        return SIZES.last()
    }

    /** Thumbnail untuk [f] (path relatif [rel]) dengan sisi terpanjang <= ukuran terdekat dari [size]; null bila tidak bisa dibuat. */
    @Synchronized
    fun get(ctx: Context, f: File, rel: String, size: Int): File? {
        if (!f.isFile || !supported(f)) return null
        val s = bucket(size)
        val out = File(dir(ctx), hash(rel) + "_" + s + "_" + hash(f.length().toString() + ":" + f.lastModified()) + ".jpg")
        if (out.exists() && out.length() > 0) return out
        val bmp = make(f, s) ?: return null
        val tmp = File(out.parentFile, out.name + ".tmp")
        try {
            FileOutputStream(tmp).use { bmp.compress(Bitmap.CompressFormat.JPEG, 80, it) }
            if (!tmp.renameTo(out)) {
                tmp.delete()
                return null
            }
        } catch (e: Exception) {
            try {
                tmp.delete()
            } catch (e2: Exception) {
            }
            return null
        } finally {
            bmp.recycle()
        }
        return out
    }

    private fun scaleDown(b: Bitmap, max: Int): Bitmap {
        val m = maxOf(b.width, b.height)
        if (m <= max) return b
        val sc = max.toFloat() / m
        val o = Bitmap.createScaledBitmap(b, maxOf(1, (b.width * sc).toInt()), maxOf(1, (b.height * sc).toInt()), true)
        if (o !== b) b.recycle()
        return o
    }

    private fun make(f: File, size: Int): Bitmap? {
        val ext = f.extension.lowercase(Locale.ROOT)
        try {
            if (ext in IMAGE) {
                val o = BitmapFactory.Options()
                o.inJustDecodeBounds = true
                BitmapFactory.decodeFile(f.path, o)
                if (o.outWidth <= 0 || o.outHeight <= 0) return null
                var sample = 1
                while (o.outWidth / (sample * 2) >= size && o.outHeight / (sample * 2) >= size) sample *= 2
                val o2 = BitmapFactory.Options()
                o2.inSampleSize = sample
                var b = BitmapFactory.decodeFile(f.path, o2) ?: return null
                if (ext == "jpg" || ext == "jpeg") {
                    val deg = try {
                        when (ExifInterface(f.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)) {
                            6 -> 90f
                            3 -> 180f
                            8 -> 270f
                            else -> 0f
                        }
                    } catch (e: Exception) {
                        0f
                    }
                    if (deg != 0f) {
                        val m = Matrix()
                        m.postRotate(deg)
                        val r = Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true)
                        if (r !== b) b.recycle()
                        b = r
                    }
                }
                return scaleDown(b, size)
            }
            val r = MediaMetadataRetriever()
            try {
                r.setDataSource(f.path)
                if (ext in VIDEO) {
                    val fr = r.getFrameAtTime(1_000_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: r.getFrameAtTime(0) ?: return null
                    return scaleDown(fr, size)
                }
                val pic = r.embeddedPicture ?: return null
                val b = BitmapFactory.decodeByteArray(pic, 0, pic.size) ?: return null
                return scaleDown(b, size)
            } finally {
                try {
                    r.release()
                } catch (e: Exception) {
                }
            }
        } catch (e: Throwable) {
            return null
        }
    }

    /** Hapus semua thumbnail milik [rel]. */
    @Synchronized
    fun purge(ctx: Context, rel: String) {
        try {
            val pre = hash(rel) + "_"
            dir(ctx).listFiles()?.forEach { if (it.name.startsWith(pre)) it.delete() }
        } catch (e: Exception) {
        }
    }

    fun purgeAll(ctx: Context, rels: Collection<String>) {
        for (r in rels) purge(ctx, r)
    }

    /** Hapus thumbnail yatim (file sumbernya sudah tidak ada di Brankas). */
    @Synchronized
    fun pruneOrphans(ctx: Context) {
        try {
            val keep = HashSet<String>()
            for (e in Vault.listAll(ctx)) keep.add(hash(e.rel) + "_")
            dir(ctx).listFiles()?.forEach { f ->
                val pre = f.name.substringBefore('_') + "_"
                if (pre !in keep) f.delete()
            }
        } catch (e: Exception) {
        }
    }
}
