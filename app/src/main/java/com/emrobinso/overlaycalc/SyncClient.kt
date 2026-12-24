package com.emrobinso.overlaycalc

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean

/** Sisi penyalin: tersambung ke HP sumber, membaca daftar Brankas dan mengunduh file. */
class SyncClient(private val ctx: Context, val host: String, val port: Int) {
    class Item(
        val rel: String,
        val name: String,
        val size: Long,
        val mtime: Long,
        val src: String,
        val tags: List<String>,
        val coll: String,
        val fav: Boolean
    )

    var serverName = ""
        private set
    var serverId = ""
        private set

    /** Nama folder yang dibagikan HP sumber, dan apakah daftarnya terpotong. */
    var shareLabel = ""
        private set
    var truncated = false
        private set

    @Volatile
    private var sock: Socket? = null

    @Volatile
    private var ch: SecureChannel? = null
    private var lastOnCode: (String) -> Unit = {}

    fun connect(onCode: (String) -> Unit) {
        close()
        lastOnCode = onCode
        val s = Socket()
        s.connect(InetSocketAddress(host, port), 6000)
        s.tcpNoDelay = true
        s.soTimeout = 90000
        sock = s
        try {
            val c = SecureChannel.open(s, false)
            c.maxFrame = 32 * 1024 * 1024
            ch = c
            onCode(c.code)
            c.sendJson(
                JSONObject().put("op", "hello").put("id", SyncId.id(ctx)).put("name", SyncId.name(ctx))
            )
            val h = c.recvJson()
            if (!h.optBoolean("ok")) throw SyncError(h.optString("err", "Ditolak"))
            serverId = h.optString("sid")
            serverName = SyncId.clean(h.optString("sname", host), 40).ifEmpty { host }
            val saved = tokenFor(ctx, serverId) ?: ""
            c.sendJson(JSONObject().put("op", "auth").put("token", saved))
            val r = c.recvJson()
            if (!r.optBoolean("ok")) throw SyncError(r.optString("err", "Ditolak"))
            val nt = r.optString("token")
            if (nt.isNotEmpty()) saveToken(ctx, serverId, serverName, nt)
        } catch (e: Exception) {
            close()
            throw e
        }
    }

    fun close() {
        try {
            sock?.close()
        } catch (e: Exception) {
        }
        sock = null
        ch = null
    }

    private fun <T> retry(block: (SecureChannel) -> T): T {
        try {
            if (ch == null) connect(lastOnCode)
            return block(ch!!)
        } catch (e: IOException) {
            connect(lastOnCode)
            return block(ch!!)
        }
    }

    fun list(): List<Item> {
        return retry { c ->
            c.sendJson(JSONObject().put("op", "list"))
            val r = c.recvJson()
            if (!r.optBoolean("ok")) throw SyncError(r.optString("err", "Gagal membaca daftar"))
            shareLabel = SyncId.clean(r.optString("label"), 80)
            truncated = r.optBoolean("cut")
            val arr = r.getJSONArray("items")
            val out = ArrayList<Item>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val ta = o.optJSONArray("t")
                val tags = ArrayList<String>()
                if (ta != null) for (k in 0 until ta.length()) tags.add(ta.getString(k))
                out.add(
                    Item(
                        o.getString("r"), o.getString("n"), o.optLong("s"), o.optLong("m"),
                        o.optString("src"), tags, o.optString("c"), o.optBoolean("f")
                    )
                )
            }
            out
        }
    }

    /** Unduh [rel] ke [dest]. Ditulis ke .part dulu, lalu diganti nama setelah lengkap. */
    fun fetch(rel: String, dest: File, onBytes: (Long, Long) -> Unit, cancel: AtomicBoolean) {
        val size = retry { c ->
            c.sendJson(JSONObject().put("op", "get").put("rel", rel))
            val r = c.recvJson()
            if (!r.optBoolean("ok")) throw SyncError(r.optString("err", "Gagal mengunduh"))
            r.getLong("size")
        }
        val part = File(dest.parentFile, dest.name + ".part")
        var done = 0L
        try {
            val c = ch ?: throw IOException("Terputus")
            FileOutputStream(part).use { out ->
                while (done < size) {
                    if (cancel.get()) throw Cancelled()
                    val b = c.recvBytes()
                    if (b.isEmpty() || done + b.size > size) throw IOException("Data tidak sesuai")
                    out.write(b)
                    done += b.size
                    onBytes(done, size)
                }
            }
            if (!part.renameTo(dest)) throw IOException("Gagal menyimpan file")
        } catch (e: Exception) {
            part.delete()
            close()
            throw e
        }
    }

    companion object {
        private fun serversFile(ctx: Context) = File(ctx.filesDir, "sync.servers")
        private fun doneFile(ctx: Context) = File(ctx.filesDir, "sync.done")

        @Synchronized
        private fun readServers(ctx: Context): MutableList<Array<String>> {
            val out = ArrayList<Array<String>>()
            val f = serversFile(ctx)
            if (!f.exists()) return out
            try {
                for (line in f.readLines()) {
                    val p = line.split("\t")
                    if (p.size >= 3) out.add(arrayOf(p[0], p[1], p[2]))
                }
            } catch (e: Exception) {
            }
            return out
        }

        @Synchronized
        fun tokenFor(ctx: Context, sid: String): String? =
            readServers(ctx).firstOrNull { it[0] == sid }?.get(2)

        /** Apakah HP sumber dengan awalan id [sid8] sudah pernah disetujui (tepercaya). */
        fun knows(ctx: Context, sid8: String): Boolean =
            readServers(ctx).any { it[0].replace("-", "").startsWith(sid8) }

        @Synchronized
        fun saveToken(ctx: Context, sid: String, name: String, token: String) {
            val list = readServers(ctx).filter { it[0] != sid }.toMutableList()
            list.add(arrayOf(sid, name.replace('\t', ' '), token))
            try {
                val sb = StringBuilder()
                for (r in list) sb.append(r[0]).append('\t').append(r[1]).append('\t').append(r[2]).append('\n')
                serversFile(ctx).writeText(sb.toString())
            } catch (e: Exception) {
            }
        }

        @Synchronized
        fun loadDone(ctx: Context): MutableSet<String> {
            val s = HashSet<String>()
            val f = doneFile(ctx)
            if (f.exists()) {
                try {
                    s.addAll(f.readLines().filter { it.isNotEmpty() })
                } catch (e: Exception) {
                }
            }
            return s
        }

        @Synchronized
        fun markDone(ctx: Context, key: String) {
            try {
                doneFile(ctx).appendText(key + "\n")
            } catch (e: Exception) {
            }
        }
    }
}

/** Mencari HP sumber di jaringan yang sama lewat NSD (mDNS). */
class SyncDiscovery(ctx: Context, private val onChange: () -> Unit) {
    class Found(val key: String, val label: String, val sid8: String, val host: String, val port: Int)

    private val appCtx = ctx.applicationContext
    private val ownSid = SyncId.sid8(ctx)
    private val nsd = appCtx.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val found = LinkedHashMap<String, Found>()
    private val queue = ArrayDeque<NsdServiceInfo>()
    private var resolving = false
    private var listener: NsdManager.DiscoveryListener? = null

    fun snapshot(): List<Found> = synchronized(found) { found.values.toList() }

    fun start() {
        if (listener != null) return
        val l = object : NsdManager.DiscoveryListener {
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                val n = serviceInfo.serviceName ?: return
                if (!n.startsWith("OCS-") || n.length < 13) return
                if (n.substring(4, 12) == ownSid) return
                synchronized(queue) { queue.addLast(serviceInfo) }
                next()
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                val n = serviceInfo.serviceName ?: return
                val removed = synchronized(found) { found.remove(n) != null }
                if (removed) onChange()
            }
        }
        listener = l
        try {
            nsd.discoverServices(SyncServer.SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, l)
        } catch (e: Exception) {
            listener = null
        }
    }

    fun stop() {
        val l = listener ?: return
        listener = null
        try {
            nsd.stopServiceDiscovery(l)
        } catch (e: Exception) {
        }
        synchronized(queue) { queue.clear() }
    }

    private fun next() {
        val si: NsdServiceInfo
        synchronized(queue) {
            if (resolving) return
            si = queue.removeFirstOrNull() ?: return
            resolving = true
        }
        try {
            nsd.resolveService(si, object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    done()
                }

                override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                    val n = serviceInfo.serviceName ?: ""
                    val h = serviceInfo.host?.hostAddress
                    if (n.length >= 13 && h != null && !h.contains(':')) {
                        val f = Found(n, n.substring(13), n.substring(4, 12), h, serviceInfo.port)
                        synchronized(found) { found[n] = f }
                        onChange()
                    }
                    done()
                }
            })
        } catch (e: Exception) {
            done()
        }
    }

    private fun done() {
        synchronized(queue) { resolving = false }
        next()
    }
}
