package com.emrobinso.overlaycalc

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale

/** Bagian murni (tanpa Android) dari transfer yang bisa dilanjutkan. */
object Resume {
    private const val CHUNK = 64 * 1024

    fun hex(b: ByteArray): String = b.joinToString("") { String.format(Locale.US, "%02x", it.toInt() and 0xff) }

    fun key(s: String): String = hex(MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8))).take(32)

    /** File .part di folder sementara (di luar Brankas) beserta catatan ukuran dan waktu ubah sumbernya. */
    class Part(dir: File, id: String) {
        val file = File(dir, key(id) + ".part")
        private val meta = File(dir, key(id) + ".meta")

        init {
            dir.mkdirs()
        }

        /** Posisi lanjut; 0 (dan bagian lama dibuang) bila file sumber sudah berubah. */
        fun offsetFor(size: Long, mtime: Long): Long {
            val saved = if (meta.isFile) meta.readText() else ""
            if (saved == "$size:$mtime" && file.isFile && file.length() <= size) return file.length()
            discard()
            meta.writeText("$size:$mtime")
            return 0L
        }

        fun discard() {
            file.delete()
            meta.delete()
        }
    }

    private fun readInto(ins: InputStream, count: Long, md: MessageDigest, onChunk: (ByteArray, Int) -> Unit) {
        val buf = ByteArray(CHUNK)
        var left = count
        while (left > 0) {
            val n = ins.read(buf, 0, minOf(left, buf.size.toLong()).toInt())
            if (n <= 0) throw IOException("File berubah saat dibaca")
            md.update(buf, 0, n)
            onChunk(buf, n)
            left -= n
        }
    }

    /** Kirim isi [f] mulai [off]; hasilnya SHA-256 seluruh file (termasuk bagian yang dilewati). */
    fun send(f: File, off: Long, size: Long, onChunk: (ByteArray, Int) -> Unit): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { ins ->
            readInto(ins, off, md) { _, _ -> }
            readInto(ins, size - off, md, onChunk)
        }
        return hex(md.digest())
    }

    /**
     * Tambahkan potongan dari [next] ke [part] mulai [off] sampai [size] byte.
     * Hasilnya SHA-256 seluruh isi [part]. Bila [next] gagal, bagian yang sudah diterima tetap tersimpan.
     */
    fun receive(part: File, off: Long, size: Long, next: () -> ByteArray, onBytes: (Long) -> Unit): String {
        val md = MessageDigest.getInstance("SHA-256")
        if (off > 0) part.inputStream().use { readInto(it, off, md) { _, _ -> } }
        var done = off
        FileOutputStream(part, off > 0).use { out ->
            while (done < size) {
                val b = next()
                if (b.isEmpty() || done + b.size > size) throw IOException("Data tidak sesuai")
                out.write(b)
                md.update(b)
                done += b.size
                onBytes(done)
            }
        }
        return hex(md.digest())
    }
}
