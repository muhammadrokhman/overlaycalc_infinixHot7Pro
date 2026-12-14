package com.emrobinso.overlaycalc

import android.content.Context
import android.content.Intent
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Ekspor / impor papan catatan (Klip atau Catatan) sebagai JSON.
 * Format: {"format":"overlaycalc.notes","version":1,...,"notes":[{id,title,text,tags,pinned,createdAt,modifiedAt}]}
 * Isi file selalu diperlakukan sebagai teks.
 */
object NotesTransfer {
    const val FORMAT = "overlaycalc.notes"
    const val VERSION = 1
    const val MAX_BYTES = 10L * 1024 * 1024
    const val ACTION_CHANGED = "com.emrobinso.overlaycalc.NOTES_CHANGED"
    private const val PIN = "!pin"
    private const val MAX_NOTES = 20000

    class Note(
        val id: String,
        val text: String,
        val tags: List<String>,
        val pinned: Boolean,
        val createdAt: Long,
        val modifiedAt: Long,
        val title: String = ""
    )

    class Preview(val total: Int, val duplicates: Int, val newTags: Int)

    private fun iso(ms: Long): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).format(Date(ms))

    private fun parseIso(s: String, fallback: Long): Long {
        if (s.isBlank()) return fallback
        return try {
            SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).parse(s)?.time ?: fallback
        } catch (e: Exception) {
            fallback
        }
    }

    private fun tagFile(ctx: Context, dirName: String) = File(ctx.filesDir, "$dirName.tags")

    private fun readTagMap(ctx: Context, dirName: String): MutableMap<String, List<String>> {
        val m = LinkedHashMap<String, List<String>>()
        try {
            val f = tagFile(ctx, dirName)
            if (f.exists()) {
                for (line in f.readLines()) {
                    val k = line.indexOf('\t')
                    if (k <= 0) continue
                    val tags = line.substring(k + 1).split(',').map { it.trim() }.filter { it.isNotEmpty() }
                    if (tags.isNotEmpty()) m[line.substring(0, k)] = tags
                }
            }
        } catch (e: Exception) {
        }
        return m
    }

    private fun writeTagMap(ctx: Context, dirName: String, m: Map<String, List<String>>) {
        val sb = StringBuilder()
        for ((k, v) in m) if (v.isNotEmpty()) sb.append(k).append('\t').append(v.joinToString(",")).append('\n')
        tagFile(ctx, dirName).writeText(sb.toString())
    }

    fun cleanTitle(t: String): String =
        t.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim().take(60)

    /** Judul bawaan: kata pertama isi catatan. */
    fun defaultTitle(text: String): String =
        text.splitToSequence(' ', '\n', '\t', '\r')
            .map { w -> w.trim { !it.isLetterOrDigit() }.toString() }
            .firstOrNull { it.isNotEmpty() }
            ?.take(40) ?: ""

    private fun titleFile(ctx: Context, dirName: String) = File(ctx.filesDir, "$dirName.titles")

    fun readTitles(ctx: Context, dirName: String): MutableMap<String, String> {
        val m = LinkedHashMap<String, String>()
        try {
            val f = titleFile(ctx, dirName)
            if (f.exists()) {
                for (line in f.readLines()) {
                    val k = line.indexOf('\t')
                    if (k <= 0) continue
                    val t = line.substring(k + 1).trim()
                    if (t.isNotEmpty()) m[line.substring(0, k)] = t
                }
            }
        } catch (e: Exception) {
        }
        return m
    }

    fun writeTitles(ctx: Context, dirName: String, m: Map<String, String>) {
        try {
            val sb = StringBuilder()
            for ((k, v) in m) if (v.isNotEmpty()) sb.append(k).append('\t').append(v).append('\n')
            titleFile(ctx, dirName).writeText(sb.toString())
        } catch (e: Exception) {
        }
    }

    private fun cleanTag(t: String): String =
        t.trim().trimStart('#').lowercase().replace(',', ' ').replace('\t', ' ').replace('\n', ' ').trim().take(30)

    /** Semua catatan papan [dirName] dari penyimpanan. */
    fun readBoard(ctx: Context, dirName: String): List<Note> {
        val tagMap = readTagMap(ctx, dirName)
        val titles = readTitles(ctx, dirName)
        val out = ArrayList<Note>()
        val files = File(ctx.filesDir, dirName).listFiles() ?: return out
        for (f in files) {
            if (!f.isFile || !f.name.endsWith(".txt")) continue
            val text = try {
                f.readText()
            } catch (e: Exception) {
                continue
            }
            val stem = f.name.removeSuffix(".txt")
            val all = tagMap[f.name] ?: emptyList()
            out.add(
                Note(
                    stem, text, all.filter { it != PIN }, PIN in all,
                    stem.toLongOrNull() ?: f.lastModified(), f.lastModified(), titles[f.name] ?: ""
                )
            )
        }
        return out.sortedBy { it.createdAt }
    }

    fun toJson(board: String, notes: List<Note>, versionName: String): String {
        val root = JSONObject()
        root.put("format", FORMAT)
        root.put("version", VERSION)
        root.put("exportedAt", iso(System.currentTimeMillis()))
        root.put("app", JSONObject().put("name", "overlaycalc").put("versionName", versionName))
        root.put("board", board)
        root.put("count", notes.size)
        val arr = JSONArray()
        for (n in notes) {
            val o = JSONObject()
            o.put("id", n.id)
            o.put("title", n.title.ifEmpty { defaultTitle(n.text) })
            o.put("text", n.text)
            o.put("tags", JSONArray(n.tags))
            o.put("pinned", n.pinned)
            o.put("createdAt", iso(n.createdAt))
            o.put("modifiedAt", iso(n.modifiedAt))
            arr.put(o)
        }
        root.put("notes", arr)
        return root.toString(2)
    }

    /** Hasil parse: catatan, atau pesan galat. */
    class Parsed(val notes: List<Note>?, val error: String?, val board: String)

    fun parse(json: String): Parsed {
        try {
            val root = JSONObject(json)
            if (root.optString("format") != FORMAT) return Parsed(null, "Bukan file catatan Overlay Calc", "")
            val ver = root.optInt("version", 0)
            if (ver < 1 || ver > VERSION) return Parsed(null, "Versi format $ver tidak didukung", "")
            val arr = root.optJSONArray("notes") ?: return Parsed(null, "Daftar catatan tidak ada", "")
            if (arr.length() > MAX_NOTES) return Parsed(null, "Terlalu banyak catatan (maks $MAX_NOTES)", "")
            val now = System.currentTimeMillis()
            val out = ArrayList<Note>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val text = o.optString("text", "")
                if (text.isEmpty()) continue
                val tags = ArrayList<String>()
                val ta = o.optJSONArray("tags")
                if (ta != null) {
                    for (k in 0 until ta.length()) {
                        val t = cleanTag(ta.optString(k, ""))
                        if (t.isNotEmpty() && t != PIN && t !in tags && tags.size < 8) tags.add(t)
                    }
                }
                val created = parseIso(o.optString("createdAt", ""), now)
                // judul otomatis (termasuk format lama: baris pertama) tidak disimpan
                val rawTitle = cleanTitle(o.optString("title", ""))
                val firstLine = text.trim().lines().firstOrNull()?.trim()?.take(60)?.trim() ?: ""
                val title = if (rawTitle == defaultTitle(text) || rawTitle == firstLine) "" else rawTitle
                out.add(
                    Note(
                        o.optString("id", ""), text, tags, o.optBoolean("pinned", false),
                        created, parseIso(o.optString("modifiedAt", ""), created), title
                    )
                )
            }
            return Parsed(out, null, root.optString("board", ""))
        } catch (e: Exception) {
            return Parsed(null, "File bukan JSON yang valid", "")
        }
    }

    fun preview(ctx: Context, dirName: String, incoming: List<Note>): Preview {
        val existing = readBoard(ctx, dirName)
        val texts = HashMap<String, Note>()
        for (n in existing) texts[n.text] = n
        val knownTags = HashSet<String>()
        for (n in existing) knownTags.addAll(n.tags)
        var dup = 0
        val newTags = HashSet<String>()
        for (n in incoming) {
            if (texts.containsKey(n.text)) dup++
            for (t in n.tags) if (t !in knownTags) newTags.add(t)
        }
        return Preview(incoming.size, dup, newTags.size)
    }

    /**
     * Terapkan impor. Duplikat = teks identik dengan catatan yang sudah ada.
     * [mergeTags] true: tag dari file digabung ke catatan duplikat; false: duplikat dilewati.
     * Mengembalikan Pair(ditambahkan, digabung).
     */
    @Synchronized
    fun apply(ctx: Context, dirName: String, incoming: List<Note>, mergeTags: Boolean): Pair<Int, Int> {
        val dir = File(ctx.filesDir, dirName)
        dir.mkdirs()
        val tagMap = readTagMap(ctx, dirName)
        val titles = readTitles(ctx, dirName)
        val byText = HashMap<String, File>()
        val files = dir.listFiles()
        if (files != null) {
            for (f in files) {
                if (!f.isFile || !f.name.endsWith(".txt")) continue
                try {
                    byText[f.readText()] = f
                } catch (e: Exception) {
                }
            }
        }
        var added = 0
        var merged = 0
        var counter = System.currentTimeMillis()
        for (n in incoming) {
            val have = byText[n.text]
            if (have != null) {
                if (mergeTags) {
                    if (n.title.isNotEmpty() && titles[have.name] == null) titles[have.name] = n.title
                    val cur = tagMap[have.name] ?: emptyList()
                    val plus = n.tags.filter { it !in cur }
                    if (plus.isNotEmpty()) {
                        val mergedList = (cur + plus).distinct()
                        val pinKept = if (PIN in mergedList || !n.pinned) mergedList else mergedList + PIN
                        tagMap[have.name] = pinKept
                        merged++
                    }
                }
                continue
            }
            var f = File(dir, "$counter.txt")
            while (f.exists()) {
                counter++
                f = File(dir, "$counter.txt")
            }
            counter++
            f.writeText(n.text)
            try {
                f.setLastModified(n.modifiedAt)
            } catch (e: Exception) {
            }
            val all = ArrayList<String>(n.tags)
            if (n.pinned) all.add(PIN)
            if (all.isNotEmpty()) tagMap[f.name] = all
            if (n.title.isNotEmpty()) titles[f.name] = n.title
            byText[n.text] = f
            added++
        }
        writeTagMap(ctx, dirName, tagMap)
        writeTitles(ctx, dirName, titles)
        notifyChanged(ctx, dirName)
        return Pair(added, merged)
    }

    fun notifyChanged(ctx: Context, dirName: String) {
        try {
            val i = Intent(ACTION_CHANGED)
            i.setPackage(ctx.packageName)
            i.putExtra("dir", dirName)
            ctx.sendBroadcast(i)
        } catch (e: Exception) {
        }
    }

    /** Baca stream sebagai teks dengan batas [MAX_BYTES]; null bila melebihi batas. */
    fun readLimited(ins: InputStream): String? {
        val bos = ByteArrayOutputStream()
        val buf = ByteArray(32 * 1024)
        var total = 0L
        while (true) {
            val n = ins.read(buf)
            if (n < 0) break
            total += n
            if (total > MAX_BYTES) return null
            bos.write(buf, 0, n)
        }
        return bos.toString("UTF-8")
    }

    /** Unduh teks dari URL https (redirect diikuti, maks 5) dengan batas ukuran. Melempar Exception bila gagal. */
    fun fetchUrl(url: String): String {
        var cur = url.trim()
        for (hop in 0 until 6) {
            if (!cur.startsWith("https://")) throw IllegalArgumentException("Hanya tautan https yang didukung")
            val c = URL(cur).openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 10000
            c.readTimeout = 20000
            try {
                val code = c.responseCode
                if (code in 300..399) {
                    val loc = c.getHeaderField("Location") ?: throw IllegalStateException("Redirect tanpa tujuan")
                    cur = URL(URL(cur), loc).toString()
                    continue
                }
                if (code != 200) throw IllegalStateException("Server membalas $code")
                if (c.contentLengthLong > MAX_BYTES) throw IllegalStateException("File terlalu besar (maks 10 MB)")
                return readLimited(c.inputStream) ?: throw IllegalStateException("File terlalu besar (maks 10 MB)")
            } finally {
                c.disconnect()
            }
        }
        throw IllegalStateException("Terlalu banyak redirect")
    }

    fun stamp(): String = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
}
