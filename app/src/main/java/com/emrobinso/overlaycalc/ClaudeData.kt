package com.emrobinso.overlaycalc

import java.io.File
import java.time.OffsetDateTime

/** Satu catatan perkiraan token dari jawaban Claude. */
data class ClaudeRecord(
    val idChat: String,
    val waktu: String,
    val giliran: Long,
    val tokenJawaban: Long,
    val tokenChat: Long,
    val saran: String
) {
    val millis: Long get() = OffsetDateTime.parse(waktu).toInstant().toEpochMilli()

    fun sameKey(o: ClaudeRecord): Boolean = idChat == o.idChat && giliran == o.giliran
}

class ClaudeSession(val start: Long, val records: List<ClaudeRecord>) {
    val end: Long get() = start + ClaudeData.SESSION_MS
}

enum class PasteState { EMPTY, INVALID, DUPLICATE, READY }

class ClaudePage(val page: Int, val pageCount: Int, val records: List<ClaudeRecord>)

/** Logika murni (tanpa API Android) supaya bisa diuji di JVM. */
object ClaudeData {
    const val TOKEN_LIMIT = 20_000L
    const val SESSION_MS = 5 * 60 * 60 * 1000L
    const val PAGE_SIZE = 20
    private const val MAX_CLIP = 200_000

    val SARAN = listOf("lanjut", "siapkan_chat_baru", "chat_baru")

    /** Ambil objek JSON valid terakhir dari teks; teks / blok kode di sekitarnya diabaikan. */
    fun parse(text: String): ClaudeRecord? {
        if (text.length > MAX_CLIP) return null
        var found: ClaudeRecord? = null
        var i = text.indexOf('{')
        while (i >= 0) {
            val reader = JsonReader(text, i)
            val record = try {
                toRecord(reader.obj(0))
            } catch (e: IllegalArgumentException) {
                null
            }
            if (record != null) found = record
            i = text.indexOf('{', if (record != null) reader.pos else i + 1)
        }
        return found
    }

    private fun toRecord(m: Map<String, Any?>): ClaudeRecord? {
        val id = m["id_chat"] as? String ?: return null
        val waktu = m["waktu"] as? String ?: return null
        val giliran = m["giliran"] as? Long ?: return null
        val jawaban = m["perkiraan_token_jawaban"] as? Long ?: return null
        val chat = m["perkiraan_token_chat"] as? Long ?: return null
        val saran = m["saran"] as? String ?: return null
        if (id.isBlank() || giliran <= 0 || jawaban < 0 || chat < 0 || saran !in SARAN) return null
        try {
            OffsetDateTime.parse(waktu).toInstant().toEpochMilli()
        } catch (e: RuntimeException) {
            return null
        }
        return ClaudeRecord(id, waktu, giliran, jawaban, chat, saran)
    }

    fun state(clip: String?, saved: List<ClaudeRecord>): PasteState {
        if (clip.isNullOrBlank()) return PasteState.EMPTY
        val r = parse(clip) ?: return PasteState.INVALID
        return if (saved.any { it.sameKey(r) }) PasteState.DUPLICATE else PasteState.READY
    }

    /** Urut dari terlama. */
    private fun sorted(records: List<ClaudeRecord>): List<ClaudeRecord> =
        records.sortedWith(compareBy<ClaudeRecord> { it.millis }.thenBy { it.giliran })

    fun latest(records: List<ClaudeRecord>): ClaudeRecord? = sorted(records).lastOrNull()

    /** Sesi urut dari terlama. Sesi baru jika data berikutnya melewati 5 jam sejak awal sesi. */
    fun sessions(records: List<ClaudeRecord>): List<ClaudeSession> {
        val out = ArrayList<ClaudeSession>()
        var start = 0L
        var group = ArrayList<ClaudeRecord>()
        for (r in sorted(records)) {
            val t = r.millis
            if (group.isEmpty() || t >= start + SESSION_MS) {
                if (group.isNotEmpty()) out.add(ClaudeSession(start, group))
                start = t
                group = ArrayList()
            }
            group.add(r)
        }
        if (group.isNotEmpty()) out.add(ClaudeSession(start, group))
        return out
    }

    /** Halaman history (mulai dari 1), data terbaru lebih dulu. */
    fun page(records: List<ClaudeRecord>, page: Int): ClaudePage {
        val all = sorted(records).asReversed()
        val count = maxOf(1, (all.size + PAGE_SIZE - 1) / PAGE_SIZE)
        val p = page.coerceIn(1, count)
        return ClaudePage(p, count, all.drop((p - 1) * PAGE_SIZE).take(PAGE_SIZE))
    }

    fun toJson(r: ClaudeRecord): String =
        "{\"id_chat\":${quote(r.idChat)},\"waktu\":${quote(r.waktu)},\"giliran\":${r.giliran}," +
            "\"perkiraan_token_jawaban\":${r.tokenJawaban},\"perkiraan_token_chat\":${r.tokenChat}," +
            "\"saran\":${quote(r.saran)}}"

    private fun quote(s: String): String {
        val b = StringBuilder("\"")
        for (c in s) {
            when {
                c == '"' || c == '\\' -> b.append('\\').append(c)
                c < ' ' -> b.append("\\u").append(c.code.toString(16).padStart(4, '0'))
                else -> b.append(c)
            }
        }
        return b.append('"').toString()
    }

    /** Pembaca JSON kecil; melempar IllegalArgumentException jika tidak sah. */
    private class JsonReader(val s: String, var pos: Int) {
        private fun peek(): Char {
            while (pos < s.length && s[pos].isWhitespace()) pos++
            require(pos < s.length)
            return s[pos]
        }

        private fun expect(c: Char) {
            require(peek() == c)
            pos++
        }

        private fun eat(c: Char): Boolean {
            if (peek() != c) return false
            pos++
            return true
        }

        fun obj(depth: Int): Map<String, Any?> {
            val m = LinkedHashMap<String, Any?>()
            expect('{')
            if (eat('}')) return m
            do {
                val k = string()
                expect(':')
                m[k] = value(depth + 1)
            } while (eat(','))
            expect('}')
            return m
        }

        private fun array(depth: Int): List<Any?> {
            val l = ArrayList<Any?>()
            expect('[')
            if (eat(']')) return l
            do {
                l.add(value(depth + 1))
            } while (eat(','))
            expect(']')
            return l
        }

        private fun value(depth: Int): Any? {
            require(depth < 20)
            return when (peek()) {
                '{' -> obj(depth)
                '[' -> array(depth)
                '"' -> string()
                else -> literal()
            }
        }

        private fun string(): String {
            expect('"')
            val b = StringBuilder()
            while (true) {
                require(pos < s.length)
                val c = s[pos++]
                if (c == '"') return b.toString()
                require(c >= ' ')
                if (c != '\\') {
                    b.append(c)
                    continue
                }
                require(pos < s.length)
                when (val e = s[pos++]) {
                    '"', '\\', '/' -> b.append(e)
                    'n' -> b.append('\n')
                    't' -> b.append('\t')
                    'r' -> b.append('\r')
                    'b' -> b.append('\b')
                    'f' -> b.append('\u000C')
                    'u' -> {
                        require(pos + 4 <= s.length)
                        b.append(s.substring(pos, pos + 4).toInt(16).toChar())
                        pos += 4
                    }
                    else -> throw IllegalArgumentException()
                }
            }
        }

        private fun literal(): Any? {
            val from = pos
            while (pos < s.length && (s[pos].isLetterOrDigit() || s[pos] in "+-.")) pos++
            val t = s.substring(from, pos)
            return when {
                t == "true" -> true
                t == "false" -> false
                t == "null" -> null
                t.matches(Regex("-?(0|[1-9][0-9]*)")) -> t.toLong()
                else -> {
                    require(t.matches(Regex("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?")))
                    t.toDouble()
                }
            }
        }
    }
}

/** Penyimpanan lokal: satu objek JSON per baris. */
class ClaudeStore(private val file: File) {
    fun load(): List<ClaudeRecord> =
        if (file.exists()) file.readLines().mapNotNull { ClaudeData.parse(it) } else emptyList()

    /** false jika id_chat + giliran sudah ada. */
    fun add(r: ClaudeRecord): Boolean {
        val all = load()
        if (all.any { it.sameKey(r) }) return false
        val tmp = File(file.path + ".tmp")
        tmp.writeText((all + r).joinToString("") { ClaudeData.toJson(it) + "\n" })
        check(tmp.renameTo(file))
        return true
    }
}
