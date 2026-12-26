package com.emrobinso.overlaycalc

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/** Akses ke chat grup dan pertukaran antar HP lewat kanal Sinkron. */
object Chat {
    @Volatile
    private var inst: ChatStore? = null

    /** Anggota grup HP ini yang baru saja menghubungi: id -> (nama, waktu). */
    private val seen = ConcurrentHashMap<String, Pair<String, Long>>()

    fun store(ctx: Context): ChatStore = inst ?: synchronized(this) {
        inst ?: ChatStore(File(ctx.applicationContext.filesDir, "chat"), SyncId.id(ctx)).also {
            try {
                it.importOld()
            } catch (e: Exception) {
            }
            inst = it
        }
    }

    fun sawMember(id: String, name: String) {
        seen[id] = name to System.currentTimeMillis()
    }

    /** Nama anggota yang aktif dalam 30 detik terakhir. */
    fun members(): List<String> {
        val min = System.currentTimeMillis() - 30_000L
        return seen.values.filter { it.second >= min }.map { it.first }.sorted()
    }

    private fun same(a: String, b: String) =
        MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))

    private fun strings(a: JSONArray?): List<String> =
        if (a == null) emptyList() else (0 until a.length()).map { a.optString(it) }

    fun opFrom(o: JSONObject) = ChatStore.Op(
        o.optString("k"), o.optString("s"), o.optString("i"), o.optString("t"),
        o.optString("x"), o.optString("r"), o.optString("o")
    )

    private fun opJson(o: ChatStore.Op) = JSONObject().put("k", o.kind).put("s", o.sid).put("i", o.id)
        .put("t", o.title).put("x", o.text).put("r", o.reply).put("o", o.oid)

    private fun changeJson(c: ChatStore.Change): JSONObject {
        val o = JSONObject().put("q", c.seq).put("s", c.session.id).put("t", c.session.title)
            .put("c", c.session.created)
        val m = c.msg ?: return o
        return o.put("i", m.id).put("b", m.by).put("n", m.name).put("w", m.time)
            .put("ed", m.editor).put("r", m.reply).put("x", m.text)
    }

    private fun changeFrom(room: String, o: JSONObject): ChatStore.Change {
        val seq = o.optLong("q")
        val s = ChatStore.Session(room, o.optString("s"), o.optString("t"), o.optLong("c"), seq)
        val id = o.optString("i")
        val m = if (id.isEmpty()) null else ChatStore.Msg(
            id, s.id, o.optString("b"), ChatStore.title(o.optString("n")), o.optLong("w"), seq,
            o.optString("ed"), o.optString("r"), ChatStore.clean(o.optString("x"))
        )
        return ChatStore.Change(seq, s, m)
    }

    /**
     * Sisi pusat (HP ini menyalakan Sinkron). Hanya untuk perangkat tepercaya; tidak pernah
     * memunculkan permintaan persetujuan. Sambungan chat tidak bisa membaca Brankas.
     */
    fun serve(
        ctx: Context, ch: SecureChannel, cid: String, cname: String,
        tokenHash: String?, proof: String, onActivity: () -> Unit
    ) {
        if (tokenHash == null || !same(proof, ChatStore.proof(tokenHash, "c", ch.binding))) {
            ch.sendJson(JSONObject().put("ok", false).put("err", "Perangkat belum tepercaya"))
            return
        }
        ch.sendJson(JSONObject().put("ok", true).put("proof", ChatStore.proof(tokenHash, "s", ch.binding)))
        val store = store(ctx)
        val room = store.self
        repeat(50) {
            val r = ch.recvJson()
            if (r.optString("op") != "chat") return
            sawMember(cid, cname)
            val done = ArrayList<String>()
            val ops = r.optJSONArray("ops") ?: JSONArray()
            for (i in 0 until minOf(ops.length(), ChatStore.BATCH)) {
                val op = opFrom(ops.optJSONObject(i) ?: continue)
                // yang tidak sah juga dianggap selesai supaya tidak dikirim terus
                store.apply(room, op, cid, cname)
                done.add(op.oid)
            }
            var since = r.optLong("since")
            if (since > store.cursor(room)) since = 0L
            val list = store.changes(room, since, ChatStore.PAGE)
            if (done.isNotEmpty() || list.isNotEmpty()) onActivity()
            ch.sendJson(
                JSONObject().put("ok", true).put("done", JSONArray(done))
                    .put("changes", JSONArray(list.map { changeJson(it) }))
                    .put("seq", list.lastOrNull()?.seq ?: since)
                    .put("more", list.size >= ChatStore.PAGE)
            )
        }
    }

    /**
     * Sisi anggota: kirim antrean ke HP pusat [sid] dan ambil perubahan grup. Blocking.
     * Melempar pengecualian bila HP itu tidak bisa dihubungi atau tidak mengenal kita.
     */
    fun exchange(ctx: Context, sid: String, host: String, port: Int) {
        val token = SyncClient.tokenFor(ctx, sid) ?: throw SyncError("Belum dipasangkan")
        val hash = SyncId.sha256Hex(token)
        val store = store(ctx)
        Socket().use { s ->
            s.connect(InetSocketAddress(host, port), 3000)
            s.tcpNoDelay = true
            s.soTimeout = 10000
            val ch = SecureChannel.open(s, false)
            ch.maxFrame = 512 * 1024
            ch.sendJson(JSONObject().put("op", "hello").put("id", SyncId.id(ctx)).put("name", SyncId.name(ctx)))
            val h = ch.recvJson()
            if (!h.optBoolean("ok") || h.optString("sid") != sid) throw SyncError("Bukan HP yang dimaksud")
            ch.sendJson(
                JSONObject().put("op", "auth").put("chat", true)
                    .put("proof", ChatStore.proof(hash, "c", ch.binding))
            )
            val a = ch.recvJson()
            if (!a.optBoolean("ok")) throw SyncError(a.optString("err", "Ditolak"))
            if (!same(a.optString("proof"), ChatStore.proof(hash, "s", ch.binding))) {
                throw IOException("HP sumber tidak bisa membuktikan identitasnya")
            }
            for (round in 0 until 50) {
                val ops = store.pendingOps(sid, ChatStore.BATCH)
                ch.sendJson(
                    JSONObject().put("op", "chat").put("since", store.cursor(sid))
                        .put("ops", JSONArray(ops.map { opJson(it) }))
                )
                val r = ch.recvJson()
                if (!r.optBoolean("ok")) throw SyncError(r.optString("err", "Gagal"))
                val arr = r.optJSONArray("changes") ?: JSONArray()
                val list = (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let { changeFrom(sid, it) } }
                store.merge(sid, strings(r.optJSONArray("done")), list, r.optLong("seq"))
                if (!r.optBoolean("more") && store.pendingOps(sid, 1).isEmpty()) break
            }
        }
    }
}
