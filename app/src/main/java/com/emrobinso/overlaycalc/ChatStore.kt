package com.emrobinso.overlaycalc

import java.io.File
import java.security.MessageDigest
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Riwayat chat mode rahasia: satu percakapan per perangkat ("hp:<id>" atau "web:<id>").
 * Disimpan sebagai teks biasa (TIDAK dienkripsi) di [dir] pada penyimpanan privat aplikasi.
 * Kotlin murni supaya bisa diuji tanpa Android.
 */
class ChatStore(private val dir: File, private val clock: () -> Long = System::currentTimeMillis) {
    class Msg(val id: String, val time: Long, val mine: Boolean, val sent: Boolean, val text: String)

    class Convo(val key: String, val name: String, val host: String, val port: Int, val unread: Int)

    @Volatile
    var onChange: (() -> Unit)? = null

    private fun index() = File(dir, "index")

    private fun fileOf(key: String): File {
        val d = MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
        return File(dir, d.take(16).joinToString("") { "%02x".format(it.toInt() and 0xff) } + ".log")
    }

    // ---------- daftar percakapan ----------

    @Synchronized
    fun convos(): List<Convo> {
        val f = index()
        if (!f.exists()) return emptyList()
        return f.readLines().mapNotNull {
            val p = it.split("\t")
            if (p.size < 5) null else Convo(p[0], p[1], p[2], p[3].toIntOrNull() ?: 0, p[4].toIntOrNull() ?: 0)
        }
    }

    fun convo(key: String): Convo? = convos().firstOrNull { it.key == key }

    fun unreadTotal(): Int = convos().sumOf { it.unread }

    private fun flat(s: String) = s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ')

    private fun put(c: Convo) {
        val list = convos().toMutableList()
        val i = list.indexOfFirst { it.key == c.key }
        if (i >= 0) list[i] = c else list.add(c)
        writeIndex(list)
    }

    private fun writeIndex(list: List<Convo>) {
        dir.mkdirs()
        index().writeText(list.joinToString("") {
            "${flat(it.key)}\t${flat(it.name)}\t${flat(it.host)}\t${it.port}\t${it.unread}\n"
        })
    }

    /** Buat atau perbarui percakapan; nilai kosong tidak menimpa yang lama. */
    @Synchronized
    fun touchConvo(key: String, name: String, host: String = "", port: Int = 0) {
        val o = convo(key)
        val n = Convo(
            key,
            name.ifEmpty { o?.name ?: key },
            host.ifEmpty { o?.host ?: "" },
            if (port > 0) port else o?.port ?: 0,
            o?.unread ?: 0
        )
        if (o == null || o.name != n.name || o.host != n.host || o.port != n.port) {
            put(n)
            onChange?.invoke()
        }
    }

    @Synchronized
    fun markRead(key: String) {
        val o = convo(key) ?: return
        if (o.unread == 0) return
        put(Convo(o.key, o.name, o.host, o.port, 0))
        onChange?.invoke()
    }

    @Synchronized
    fun delete(key: String) {
        fileOf(key).delete()
        writeIndex(convos().filter { it.key != key })
        onChange?.invoke()
    }

    // ---------- pesan ----------

    @Synchronized
    fun messages(key: String): List<Msg> {
        val f = fileOf(key)
        if (!f.exists()) return emptyList()
        return f.readLines().mapNotNull {
            val p = it.split("\t", limit = 5)
            if (p.size < 5) null
            else Msg(p[0], p[1].toLongOrNull() ?: 0L, p[2] == "1", p[3] == "1", unescape(p[4]))
        }
    }

    private fun save(key: String, list: List<Msg>) {
        dir.mkdirs()
        fileOf(key).writeText(list.takeLast(MAX_MSG).joinToString("") {
            "${it.id}\t${it.time}\t${if (it.mine) 1 else 0}\t${if (it.sent) 1 else 0}\t${escape(it.text)}\n"
        })
    }

    /** Pesan keluar baru (belum terkirim). Null bila teks kosong. */
    @Synchronized
    fun send(key: String, text: String): Msg? {
        val t = clean(text)
        if (t.isEmpty()) return null
        touchConvo(key, "")
        val m = Msg(UUID.randomUUID().toString().replace("-", ""), clock(), true, false, t)
        save(key, messages(key) + m)
        onChange?.invoke()
        return m
    }

    /** Pesan masuk. Id yang sama hanya disimpan sekali; mengembalikan true bila id sah. */
    @Synchronized
    fun receive(key: String, id: String, text: String): Boolean {
        if (!ID.matches(id)) return false
        val t = clean(text)
        if (t.isEmpty()) return false
        val list = messages(key)
        if (list.any { it.id == id && !it.mine }) return true
        touchConvo(key, "")
        save(key, list + Msg(id, clock(), false, true, t))
        val o = convo(key)!!
        put(Convo(o.key, o.name, o.host, o.port, o.unread + 1))
        onChange?.invoke()
        return true
    }

    fun unsent(key: String, max: Int): List<Msg> = messages(key).filter { it.mine && !it.sent }.take(max)

    @Synchronized
    fun markSent(key: String, ids: Collection<String>) {
        if (ids.isEmpty()) return
        val list = messages(key)
        if (list.none { it.mine && !it.sent && it.id in ids }) return
        save(key, list.map { if (it.mine && it.id in ids) Msg(it.id, it.time, true, true, it.text) else it })
        onChange?.invoke()
    }

    companion object {
        const val MAX_MSG = 500
        const val MAX_LEN = 2000
        const val BATCH = 5
        private val ID = Regex("[0-9a-f]{32}")

        fun clean(s: String): String {
            val sb = StringBuilder()
            for (ch in s) if (ch == '\n' || ch >= ' ') sb.append(ch) else sb.append(' ')
            return sb.toString().trim().take(MAX_LEN)
        }

        private fun escape(s: String) = s.replace("\\", "\\\\").replace("\n", "\\n").replace("\t", "\\t")

        private fun unescape(s: String): String {
            val sb = StringBuilder()
            var i = 0
            while (i < s.length) {
                val c = s[i]
                if (c == '\\' && i + 1 < s.length) {
                    val n = s[++i]
                    sb.append(if (n == 'n') '\n' else if (n == 't') '\t' else n)
                } else {
                    sb.append(c)
                }
                i++
            }
            return sb.toString()
        }

        /**
         * Bukti kepemilikan token tanpa mengirimnya. [tokenHash] = SHA-256 token (yang disimpan sumber),
         * [role] membedakan arah, [binding] mengikat bukti ke kunci sesi (menangkal perantara).
         */
        fun proof(tokenHash: String, role: String, binding: String): String {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(tokenHash.toByteArray(Charsets.UTF_8), "HmacSHA256"))
            return mac.doFinal((role + binding).toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        }
    }
}
