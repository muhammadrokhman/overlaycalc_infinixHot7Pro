package com.emrobinso.overlaycalc

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Mengambil gambar satu pin Pinterest dari tautan yang dibagikan (tanpa login).
 * Hanya dipanggil saat pengguna membagikan tautan pin ke aplikasi ini.
 * Catatan: ketentuan layanan Pinterest membatasi pengambilan otomatis; struktur halaman bisa berubah.
 */
object PinterestFetcher {
    class Result(val title: String, val pinId: String, val imageUrl: String, val file: File)

    private const val UA = "Mozilla/5.0 (Linux; Android 10; Mobile) AppleWebKit/537.36 Chrome/120.0 Mobile Safari/537.36"
    private const val MAX_HTML = 600 * 1024
    private const val MAX_IMG = 25L * 1024 * 1024

    private val urlRe = Regex("https?://[^\\s]+")

    /** URL Pinterest pertama di teks, atau null. */
    fun findUrl(text: String): String? {
        for (m in urlRe.findAll(text)) {
            val u = m.value.trimEnd('.', ',', ')', ']', '>')
            if (isPinterestHost(hostOf(u))) return u
        }
        return null
    }

    private fun hostOf(u: String): String = try {
        URL(u).host.lowercase()
    } catch (e: Exception) {
        ""
    }

    private fun isPinterestHost(h: String): Boolean =
        h == "pin.it" || h == "pinterest.com" || h.endsWith(".pinterest.com") ||
            (h.startsWith("pinterest.") && h.length <= 20)

    private fun isImageHost(h: String): Boolean = h == "pinimg.com" || h.endsWith(".pinimg.com")

    private fun open(u: String, accept: String): HttpURLConnection {
        val c = URL(u).openConnection() as HttpURLConnection
        c.instanceFollowRedirects = false
        c.connectTimeout = 10000
        c.readTimeout = 15000
        c.setRequestProperty("User-Agent", UA)
        c.setRequestProperty("Accept", accept)
        c.setRequestProperty("Accept-Language", "en-US,en;q=0.8")
        return c
    }

    /** Ikuti redirect manual (maks 6), hanya https ke host Pinterest. Mengembalikan (url akhir, html). */
    private fun fetchHtml(start: String): Pair<String, String>? {
        var cur = start.replace("http://", "https://")
        for (hop in 0 until 6) {
            if (!isPinterestHost(hostOf(cur))) return null
            val c = open(cur, "text/html,application/xhtml+xml")
            try {
                val code = c.responseCode
                if (code in 300..399) {
                    val loc = c.getHeaderField("Location") ?: return null
                    cur = URL(URL(cur), loc).toString().replace("http://", "https://")
                    continue
                }
                if (code != 200) return null
                val ins = c.inputStream
                val bos = ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                while (bos.size() < MAX_HTML) {
                    val n = ins.read(buf)
                    if (n < 0) break
                    bos.write(buf, 0, n)
                }
                return Pair(cur, bos.toString("UTF-8"))
            } finally {
                c.disconnect()
            }
        }
        return null
    }

    private fun unescape(s: String): String =
        s.replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'")
            .replace("&#x27;", "'").replace("&lt;", "<").replace("&gt;", ">").trim()

    private fun meta(html: String, prop: String): String {
        val tagRe = Regex("<meta\\s[^>]*>", RegexOption.IGNORE_CASE)
        for (m in tagRe.findAll(html)) {
            val tag = m.value
            val p = attr(tag, "property").ifEmpty { attr(tag, "name") }
            if (p.equals(prop, ignoreCase = true)) {
                val v = attr(tag, "content")
                if (v.isNotEmpty()) return unescape(v)
            }
        }
        return ""
    }

    private fun attr(tag: String, name: String): String {
        val m = Regex("\\b$name\\s*=\\s*(\"([^\"]*)\"|'([^']*)')", RegexOption.IGNORE_CASE).find(tag) ?: return ""
        return m.groupValues[2].ifEmpty { m.groupValues[3] }
    }

    private fun pinIdOf(u: String): String {
        val m = Regex("/pin/(?:[^/]*--)?(\\d+)").find(u)
        return m?.groupValues?.get(1) ?: ""
    }

    private fun download(u: String, dest: File): Boolean {
        var cur = u
        for (hop in 0 until 4) {
            if (!cur.startsWith("https://") || !isImageHost(hostOf(cur))) return false
            val c = open(cur, "image/*")
            try {
                val code = c.responseCode
                if (code in 300..399) {
                    val loc = c.getHeaderField("Location") ?: return false
                    cur = URL(URL(cur), loc).toString()
                    continue
                }
                if (code != 200) return false
                val ct = c.contentType ?: ""
                if (!ct.startsWith("image/")) return false
                var total = 0L
                c.inputStream.use { ins ->
                    FileOutputStream(dest).use { out ->
                        val buf = ByteArray(32 * 1024)
                        while (true) {
                            val n = ins.read(buf)
                            if (n < 0) break
                            total += n
                            if (total > MAX_IMG) return false
                            out.write(buf, 0, n)
                        }
                    }
                }
                return total > 0
            } finally {
                c.disconnect()
            }
        }
        return false
    }

    private fun extOf(u: String): String {
        val path = u.substringBefore('?').lowercase()
        for (e in listOf("png", "webp", "gif", "jpeg", "jpg")) if (path.endsWith(".$e")) return e
        return "jpg"
    }

    /** Ambil gambar pin ke folder [dir]. Mengembalikan null bila gagal di langkah mana pun. */
    fun fetch(url: String, dir: File): Result? {
        try {
            val page = fetchHtml(url) ?: return null
            val html = page.second
            val og = meta(html, "og:image")
            if (og.isEmpty()) return null
            val title = meta(html, "og:title").ifEmpty { meta(html, "twitter:title") }
            val id = pinIdOf(page.first)
            val base = Vault.sanitize(
                (if (title.isNotEmpty()) title else "Pin $id").let { if (it.length > 40) it.substring(0, 40) else it }
            ).ifBlank { "Pin $id" }

            // Coba versi resolusi asli dulu, lalu gambar dari og:image.
            val candidates = ArrayList<String>()
            val sized = Regex("/(\\d+x|\\d+x\\d+)/").find(og)
            if (sized != null) candidates.add(og.replaceFirst(sized.value, "/originals/"))
            candidates.add(og)
            for (cand in candidates) {
                val target = FileOps.uniqueTarget(dir, base + "." + extOf(cand))
                if (download(cand, target)) return Result(title, id, cand, target)
                try {
                    target.delete()
                } catch (e: Exception) {
                }
            }
        } catch (e: Exception) {
        }
        return null
    }
}
