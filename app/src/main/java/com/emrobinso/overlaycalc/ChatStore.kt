package com.emrobinso.overlaycalc

import java.io.File
import java.security.MessageDigest
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Chat grup mode rahasia. Satu "room" = satu HP pusat; semua perangkat yang tersambung ke HP itu
 * berada di grup yang sama, dan room berisi banyak sesi chat.
 *
 * HP pusat ([self] == id room) memberi nomor urut (seq) pada tiap perubahan. Anggota menyimpan salinan,
 * mengantrekan perubahannya ([Op]) dan mengambil perubahan dengan seq lebih baru.
 *
 * Disimpan sebagai teks biasa (TIDAK dienkripsi) di [dir]. Kotlin murni supaya bisa diuji tanpa Android.
 */
class ChatStore(
    private val dir: File,
    val self: String,
    private val clock: () -> Long = System::currentTimeMillis
) {
    class Room(val id: String, val name: String, val host: String, val port: Int, val seq: Long)

    data class Session(
        val room: String, val id: String, val title: String, val created: Long, val seq: Long,
        val pinned: Boolean = false, val unread: Int = 0
    )

    data class Msg(
        val id: String, val sid: String, val by: String, val name: String, val time: Long, val seq: Long,
        val editor: String, val reply: String, val text: String,
        val pinned: Boolean = false, val pending: Boolean = false
    )

    /** Perubahan: "s" sesi baru, "r" ganti judul, "m" pesan baru, "e" edit pesan. */
    data class Op(
        val kind: String, val sid: String, val id: String = "", val title: String = "",
        val text: String = "", val reply: String = "", val oid: String = newId()
    )

    /** Satu catatan yang berubah: sesi (msg == null) atau pesan beserta judul sesinya. */
    class Change(val seq: Long, val session: Session, val msg: Msg?)

    private class Data(
        val sessions: LinkedHashMap<String, Session> = LinkedHashMap(),
        val msgs: LinkedHashMap<String, Msg> = LinkedHashMap(),
        val ops: ArrayList<Op> = ArrayList()
    )

    @Volatile
    var onChange: (() -> Unit)? = null

    private val cache = HashMap<String, Data>()

    // ---------- room ----------

    private fun roomsFile() = File(dir, "rooms")

    @Synchronized
    fun rooms(): List<Room> {
        val f = roomsFile()
        if (!f.exists()) return emptyList()
        return f.readLines().mapNotNull {
            val p = it.split("\t")
            if (p.size < 5) null
            else Room(unescape(p[0]), unescape(p[1]), p[2], p[3].toIntOrNull() ?: 0, p[4].toLongOrNull() ?: 0L)
        }
    }

    fun room(id: String): Room? = rooms().firstOrNull { it.id == id }

    private fun putRoom(r: Room) {
        val list = rooms().toMutableList()
        val i = list.indexOfFirst { it.id == r.id }
        if (i >= 0) list[i] = r else list.add(r)
        write(roomsFile(), list.joinToString("") {
            "${escape(it.id)}\t${escape(it.name)}\t${escape(it.host)}\t${it.port}\t${it.seq}\n"
        })
    }

    /** Buat atau perbarui room; nilai kosong tidak menimpa yang lama. */
    @Synchronized
    fun touchRoom(id: String, name: String, host: String = "", port: Int = 0) {
        val o = room(id)
        val n = Room(
            id,
            name.ifEmpty { o?.name ?: "" },
            host.ifEmpty { o?.host ?: "" },
            if (port > 0) port else o?.port ?: 0,
            o?.seq ?: 0L
        )
        if (o == null || o.name != n.name || o.host != n.host || o.port != n.port) {
            putRoom(n)
            onChange?.invoke()
        }
    }

    private fun seqOf(room: String) = room(room)?.seq ?: 0L

    private fun setSeq(room: String, seq: Long) {
        val o = room(room) ?: Room(room, "", "", 0, 0L)
        putRoom(Room(o.id, o.name, o.host, o.port, seq))
    }

    private fun nextSeq(room: String): Long {
        val n = seqOf(room) + 1
        setSeq(room, n)
        return n
    }

    // ---------- berkas ----------

    private fun fileOf(room: String): File {
        val d = MessageDigest.getInstance("SHA-256").digest(room.toByteArray(Charsets.UTF_8))
        return File(dir, "r_" + d.take(16).joinToString("") { "%02x".format(it.toInt() and 0xff) })
    }

    private fun write(f: File, s: String) {
        dir.mkdirs()
        val tmp = File(dir, f.name + ".tmp")
        tmp.writeText(s)
        if (!tmp.renameTo(f)) {
            f.writeText(s)
            tmp.delete()
        }
    }

    private fun data(room: String): Data = cache.getOrPut(room) {
        val d = Data()
        val f = fileOf(room)
        if (f.exists()) {
            for (line in f.readLines()) {
                val p = line.split("\t").map { unescape(it) }
                when {
                    p[0] == "S" && p.size >= 7 -> d.sessions[p[1]] = Session(
                        room, p[1], p[2], p[3].toLongOrNull() ?: 0L, p[4].toLongOrNull() ?: 0L,
                        p[5] == "1", p[6].toIntOrNull() ?: 0
                    )
                    p[0] == "M" && p.size >= 12 -> d.msgs[p[1]] = Msg(
                        p[1], p[2], p[3], p[4], p[5].toLongOrNull() ?: 0L, p[6].toLongOrNull() ?: 0L,
                        p[7], p[8], p[9], p[10] == "1", p[11] == "1"
                    )
                    p[0] == "O" && p.size >= 8 -> d.ops.add(Op(p[1], p[2], p[3], p[4], p[5], p[6], p[7]))
                }
            }
        }
        d
    }

    private fun save(room: String) {
        val d = data(room)
        val sb = StringBuilder()
        fun line(vararg f: Any) {
            sb.append(f.joinToString("\t") { escape(it.toString()) }).append('\n')
        }
        for (s in d.sessions.values) line("S", s.id, s.title, s.created, s.seq, if (s.pinned) 1 else 0, s.unread)
        for (m in d.msgs.values) line(
            "M", m.id, m.sid, m.by, m.name, m.time, m.seq, m.editor, m.reply, m.text,
            if (m.pinned) 1 else 0, if (m.pending) 1 else 0
        )
        for (o in d.ops) line("O", o.kind, o.sid, o.id, o.title, o.text, o.reply, o.oid)
        write(fileOf(room), sb.toString())
    }

    // ---------- baca ----------

    @Synchronized
    fun messages(room: String, sid: String): List<Msg> =
        data(room).msgs.values.filter { it.sid == sid }.sortedWith(compareBy<Msg> { it.pending }.thenBy { it.time })

    @Synchronized
    fun message(room: String, id: String): Msg? = data(room).msgs[id]

    @Synchronized
    fun session(room: String, sid: String): Session? = data(room).sessions[sid]

    /** Waktu aktivitas terakhir sebuah sesi. */
    @Synchronized
    fun lastTime(s: Session): Long =
        data(s.room).msgs.values.filter { it.sid == s.id }.maxOfOrNull { it.time } ?: s.created

    /** Semua sesi: tersemat dulu, lalu yang paling baru aktif. */
    @Synchronized
    fun sessions(): List<Session> {
        val ids = LinkedHashSet<String>()
        ids.add(self)
        for (r in rooms()) ids.add(r.id)
        ids.add(ARCHIVE)
        val last = HashMap<String, Long>()
        val all = ArrayList<Session>()
        for (r in ids) {
            val d = data(r)
            for (m in d.msgs.values) {
                val k = "$r/${m.sid}"
                if (m.time > (last[k] ?: 0L)) last[k] = m.time
            }
            all.addAll(d.sessions.values)
        }
        return all.sortedWith(
            compareByDescending<Session> { it.pinned }.thenByDescending { last["${it.room}/${it.id}"] ?: it.created }
        )
    }

    fun unreadTotal(): Int = sessions().sumOf { it.unread }

    @Synchronized
    fun pendingOps(room: String, max: Int): List<Op> = data(room).ops.take(max)

    @Synchronized
    fun cursor(room: String): Long = seqOf(room)

    // ---------- tindakan lokal (tidak dikirim ke perangkat lain) ----------

    private fun updateSession(room: String, sid: String, f: (Session) -> Session) {
        val d = data(room)
        val o = d.sessions[sid] ?: return
        val n = f(o)
        if (n == o) return
        d.sessions[sid] = n
        save(room)
        onChange?.invoke()
    }

    @Synchronized
    fun pinSession(room: String, sid: String, on: Boolean) = updateSession(room, sid) { it.copy(pinned = on) }

    @Synchronized
    fun markRead(room: String, sid: String) = updateSession(room, sid) { it.copy(unread = 0) }

    @Synchronized
    fun pinMessage(room: String, id: String, on: Boolean) {
        val d = data(room)
        val m = d.msgs[id] ?: return
        d.msgs[id] = m.copy(pinned = on)
        save(room)
        onChange?.invoke()
    }

    /** Hapus sesi di perangkat ini saja. */
    @Synchronized
    fun deleteSession(room: String, sid: String) {
        val d = data(room)
        d.sessions.remove(sid)
        d.msgs.values.removeAll { it.sid == sid }
        d.ops.removeAll { it.sid == sid }
        save(room)
        onChange?.invoke()
    }

    // ---------- perubahan isi ----------

    /**
     * Tindakan pengguna di perangkat ini. Di room sendiri langsung berlaku; di room HP lain disimpan
     * sebagai tertunda sampai HP pusat menerimanya. Mengembalikan false bila tidak sah.
     */
    @Synchronized
    fun act(room: String, op: Op, myName: String): Boolean {
        if (room == ARCHIVE) return false
        if (room == self) return apply(room, op, self, myName)
        val d = data(room)
        val t = clean(op.text)
        when (op.kind) {
            "s" -> d.sessions[op.sid] = Session(room, op.sid, title(op.title), clock(), 0L)
            "r" -> {
                val s = d.sessions[op.sid] ?: return false
                d.sessions[op.sid] = s.copy(title = title(op.title))
            }
            "m" -> {
                val s = d.sessions[op.sid] ?: return false
                if (t.isEmpty()) return false
                d.msgs[op.id] = Msg(op.id, s.id, self, myName, clock(), 0L, "", op.reply, t, pending = true)
            }
            "e" -> {
                val m = d.msgs[op.id] ?: return false
                if (t.isEmpty() || t == m.text) return false
                d.msgs[op.id] = m.copy(text = t, editor = myName, pending = true)
            }
            else -> return false
        }
        val s = d.sessions[op.sid]
        d.ops.add(op.copy(text = t, title = if (op.kind == "m") s?.title ?: "" else op.title))
        save(room)
        onChange?.invoke()
        return true
    }

    /**
     * Sisi HP pusat: terapkan perubahan dari [by] (identitas sudah diperiksa pemanggil) dan beri seq.
     * Aman diulang. Mengembalikan false bila tidak sah.
     */
    @Synchronized
    fun apply(room: String, op: Op, by: String, name: String): Boolean {
        if (!ID.matches(op.sid)) return false
        val d = data(room)
        val s = d.sessions[op.sid]
        val t = clean(op.text)
        when (op.kind) {
            "s" -> {
                if (s != null) return true
                if (d.sessions.size >= MAX_SESSIONS) return false
                d.sessions[op.sid] = Session(room, op.sid, title(op.title), clock(), nextSeq(room))
            }
            "r" -> {
                if (s == null) return false
                d.sessions[op.sid] = s.copy(title = title(op.title), seq = nextSeq(room))
            }
            "m" -> {
                if (!ID.matches(op.id) || t.isEmpty()) return false
                if (d.msgs.containsKey(op.id)) return true
                if (s == null) {
                    // sesi sudah dihapus di HP pusat: dibuat lagi supaya pesan tidak hilang
                    if (d.sessions.size >= MAX_SESSIONS) return false
                    d.sessions[op.sid] = Session(room, op.sid, title(op.title), clock(), nextSeq(room))
                }
                val reply = if (ID.matches(op.reply)) op.reply else ""
                d.msgs[op.id] = Msg(op.id, op.sid, by, name, clock(), nextSeq(room), "", reply, t)
                if (by != self) {
                    val x = d.sessions[op.sid]!!
                    d.sessions[op.sid] = x.copy(unread = x.unread + 1)
                }
                trim(d, op.sid)
            }
            "e" -> {
                val m = d.msgs[op.id] ?: return false
                if (m.sid != op.sid || t.isEmpty()) return false
                if (t == m.text) return true
                d.msgs[op.id] = m.copy(text = t, editor = name, seq = nextSeq(room))
            }
            else -> return false
        }
        save(room)
        onChange?.invoke()
        return true
    }

    private fun trim(d: Data, sid: String) {
        val list = d.msgs.values.filter { it.sid == sid }
        for (m in list.take(maxOf(0, list.size - MAX_MSG))) d.msgs.remove(m.id)
    }

    /** Sisi HP pusat: perubahan setelah [since], urut seq. */
    @Synchronized
    fun changes(room: String, since: Long, max: Int): List<Change> {
        val d = data(room)
        val out = ArrayList<Change>()
        for (s in d.sessions.values) if (s.seq > since) out.add(Change(s.seq, s, null))
        for (m in d.msgs.values) {
            if (m.seq <= since) continue
            val s = d.sessions[m.sid] ?: continue
            out.add(Change(m.seq, s, m))
        }
        return out.sortedBy { it.seq }.take(max)
    }

    /** Sisi anggota: buang antrean yang sudah diterima HP pusat, gabungkan perubahan, simpan penanda. */
    @Synchronized
    fun merge(room: String, done: Collection<String>, changes: List<Change>, cursor: Long) {
        val d = data(room)
        var dirty = d.ops.removeAll { it.oid in done }
        for (c in changes) {
            val s = c.session
            if (!ID.matches(s.id)) continue
            val old = d.sessions[s.id]
            val renaming = d.ops.any { it.kind == "r" && it.sid == s.id }
            // pesan membawa judul sesi; judul hanya diambil dari catatan sesi atau bila sesinya belum ada
            if (old == null) {
                d.sessions[s.id] = Session(room, s.id, title(s.title), s.created, s.seq)
                dirty = true
            } else if (c.msg == null && !renaming) {
                d.sessions[s.id] = old.copy(title = title(s.title), created = s.created, seq = s.seq)
                dirty = true
            }
            val m = c.msg ?: continue
            if (!ID.matches(m.id)) continue
            val prev = d.msgs[m.id]
            if (d.ops.any { it.kind == "e" && it.id == m.id }) continue
            d.msgs[m.id] = m.copy(sid = s.id, pinned = prev?.pinned ?: false, pending = false)
            if (prev == null && m.by != self) {
                val x = d.sessions[s.id]!!
                d.sessions[s.id] = x.copy(unread = x.unread + 1)
            }
            trim(d, s.id)
            dirty = true
        }
        // pesan yang sudah diterima tapi tidak ikut kembali (mis. dihapus di pusat) tidak lagi tertunda
        for (m in d.msgs.values.toList()) {
            if (m.pending && d.ops.none { it.id == m.id }) {
                d.msgs[m.id] = m.copy(pending = false)
                dirty = true
            }
        }
        if (seqOf(room) != cursor) setSeq(room, cursor)
        if (dirty) {
            save(room)
            onChange?.invoke()
        }
    }

    /** Pindahkan riwayat chat versi 1-lawan-1 ke arsip baca-saja. Berkas lama tidak dihapus. */
    @Synchronized
    fun importOld() {
        val index = File(dir, "index")
        val mark = File(dir, "imported")
        if (!index.exists() || mark.exists()) return
        val d = data(ARCHIVE)
        for (line in index.readLines()) {
            val p = line.split("\t")
            if (p.size < 2) continue
            val dg = MessageDigest.getInstance("SHA-256").digest(p[0].toByteArray(Charsets.UTF_8))
            val f = File(dir, dg.take(16).joinToString("") { "%02x".format(it.toInt() and 0xff) } + ".log")
            if (!f.exists()) continue
            val sid = newId()
            var first = 0L
            for (row in f.readLines()) {
                val q = row.split("\t", limit = 5)
                if (q.size < 5 || !ID.matches(q[0])) continue
                val time = q[1].toLongOrNull() ?: 0L
                if (first == 0L) first = time
                val mine = q[2] == "1"
                d.msgs[q[0]] = Msg(q[0], sid, if (mine) self else "", if (mine) "Saya" else p[1], time, 0L, "", "", unescape(q[4]))
            }
            if (first != 0L) d.sessions[sid] = Session(ARCHIVE, sid, "Lama: " + p[1], first, 0L)
        }
        save(ARCHIVE)
        mark.writeText("1")
    }

    companion object {
        const val ARCHIVE = "arsip"
        const val MAX_MSG = 500
        const val MAX_SESSIONS = 100
        const val MAX_LEN = 2000
        const val MAX_TITLE = 40
        const val BATCH = 5
        const val PAGE = 20
        val ID = Regex("[0-9a-f]{32}")

        fun newId(): String = UUID.randomUUID().toString().replace("-", "")

        fun clean(s: String): String {
            val sb = StringBuilder()
            for (ch in s) if (ch == '\n' || ch >= ' ') sb.append(ch) else sb.append(' ')
            return sb.toString().trim().take(MAX_LEN)
        }

        fun title(s: String): String = clean(s).replace('\n', ' ').take(MAX_TITLE).ifEmpty { "Sesi chat" }

        private fun escape(s: String) =
            s.replace("\\", "\\\\").replace("\n", "\\n").replace("\t", "\\t").replace("\r", "\\r")

        private fun unescape(s: String): String {
            val sb = StringBuilder()
            var i = 0
            while (i < s.length) {
                val c = s[i]
                if (c == '\\' && i + 1 < s.length) {
                    val n = s[++i]
                    sb.append(if (n == 'n') '\n' else if (n == 't') '\t' else if (n == 'r') '\r' else n)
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
