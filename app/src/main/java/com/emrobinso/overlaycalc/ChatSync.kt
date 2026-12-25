package com.emrobinso.overlaycalc

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest

/** Akses ke riwayat chat dan pertukaran pesan antar HP lewat kanal Sinkron. */
object Chat {
    @Volatile
    private var inst: ChatStore? = null

    fun store(ctx: Context): ChatStore = inst ?: synchronized(this) {
        inst ?: ChatStore(File(ctx.applicationContext.filesDir, "chat")).also { inst = it }
    }

    private fun same(a: String, b: String) =
        MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))

    private fun encode(list: List<ChatStore.Msg>): JSONArray {
        val a = JSONArray()
        for (m in list) a.put(JSONObject().put("i", m.id).put("x", m.text))
        return a
    }

    private fun strings(a: JSONArray?): List<String> =
        if (a == null) emptyList() else (0 until a.length()).map { a.optString(it) }

    /** Simpan pesan masuk; mengembalikan id yang diterima. */
    private fun accept(store: ChatStore, key: String, a: JSONArray?): List<String> {
        val got = ArrayList<String>()
        if (a == null) return got
        for (i in 0 until minOf(a.length(), ChatStore.BATCH)) {
            val o = a.optJSONObject(i) ?: continue
            val id = o.optString("i")
            if (store.receive(key, id, o.optString("x"))) got.add(id)
        }
        return got
    }

    /**
     * Sisi sumber (HP ini menyalakan Sinkron). Hanya untuk perangkat tepercaya; tidak pernah
     * memunculkan permintaan persetujuan. Sambungan chat tidak bisa membaca Brankas.
     */
    fun serve(ctx: Context, ch: SecureChannel, cid: String, tokenHash: String?, proof: String, onActivity: () -> Unit) {
        if (tokenHash == null || !same(proof, ChatStore.proof(tokenHash, "c", ch.binding))) {
            ch.sendJson(JSONObject().put("ok", false).put("err", "Perangkat belum tepercaya"))
            return
        }
        ch.sendJson(JSONObject().put("ok", true).put("proof", ChatStore.proof(tokenHash, "s", ch.binding)))
        val store = store(ctx)
        val key = "hp:$cid"
        repeat(3) {
            val r = ch.recvJson()
            if (r.optString("op") != "chat") return
            val ack = strings(r.optJSONArray("ack"))
            store.markSent(key, ack)
            val got = accept(store, key, r.optJSONArray("msgs"))
            if (got.isNotEmpty() || ack.isNotEmpty()) onActivity()
            ch.sendJson(
                JSONObject().put("ok", true).put("got", JSONArray(got))
                    .put("msgs", encode(store.unsent(key, ChatStore.BATCH)))
            )
        }
    }

    /**
     * Sisi penyalin: kirim pesan tertunda ke HP [sid] dan ambil balasannya. Blocking.
     * Melempar pengecualian bila HP itu tidak bisa dihubungi atau tidak mengenal kita.
     */
    fun exchange(ctx: Context, sid: String, host: String, port: Int) {
        val token = SyncClient.tokenFor(ctx, sid) ?: throw SyncError("Belum dipasangkan")
        val hash = SyncId.sha256Hex(token)
        val store = store(ctx)
        val key = "hp:$sid"
        Socket().use { s ->
            s.connect(InetSocketAddress(host, port), 3000)
            s.tcpNoDelay = true
            s.soTimeout = 10000
            val ch = SecureChannel.open(s, false)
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
            var ack: List<String> = emptyList()
            // putaran kedua mengonfirmasi pesan yang baru diterima
            for (round in 0 until 2) {
                ch.sendJson(
                    JSONObject().put("op", "chat").put("ack", JSONArray(ack))
                        .put("msgs", encode(store.unsent(key, ChatStore.BATCH)))
                )
                val r = ch.recvJson()
                if (!r.optBoolean("ok")) throw SyncError(r.optString("err", "Gagal"))
                store.markSent(key, strings(r.optJSONArray("got")))
                ack = accept(store, key, r.optJSONArray("msgs"))
                if (ack.isEmpty()) break
            }
            if (ack.isNotEmpty()) {
                ch.sendJson(JSONObject().put("op", "chat").put("ack", JSONArray(ack)).put("msgs", JSONArray()))
                ch.recvJson()
            }
        }
    }
}
