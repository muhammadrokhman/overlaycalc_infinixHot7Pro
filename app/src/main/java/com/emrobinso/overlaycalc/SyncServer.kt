package com.emrobinso.overlaycalc

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Sisi sumber fitur Sinkron: melayani isi Brankas, atau satu folder pilihan, (hanya baca)
 * ke HP lain yang sudah disetujui.
 * Mati secara default, hidup manual, dan mati otomatis setelah tidak dipakai.
 */
object SyncServer {
    const val PORT = 48731
    const val SERVICE_TYPE = "_ocalcsync._tcp."
    private const val IDLE_MS = 15 * 60 * 1000L
    private const val MAX_CONN = 6
    private const val MAX_LIST = 5000
    const val MAX_PUSH_BYTES = 900_000
    const val MAX_PUSH_NOTES = 100
    private const val KEY_DIR = "sync_share_dir"
    private const val KEY_LABEL = "sync_share_label"

    class Pending(val id: String, val name: String, val code: String) {
        private val latch = CountDownLatch(1)

        @Volatile
        var allowed = false

        fun resolve(ok: Boolean) {
            allowed = ok
            latch.countDown()
        }

        fun await(ms: Long): Boolean {
            return try {
                latch.await(ms, TimeUnit.MILLISECONDS) && allowed
            } catch (e: InterruptedException) {
                false
            }
        }
    }

    /** Catatan yang dikirim HP lain dan menunggu diterima atau ditolak. */
    class NotePush(val name: String, val code: String, val notes: List<NotesTransfer.Note>) {
        private val latch = CountDownLatch(1)

        /** Papan tujuan bila diterima; null berarti ditolak. */
        @Volatile
        var board: String? = null
            private set

        fun resolve(toBoard: String?) {
            board = toBoard
            latch.countDown()
        }

        fun await(ms: Long): String? {
            return try {
                if (latch.await(ms, TimeUnit.MILLISECONDS)) board else null
            } catch (e: InterruptedException) {
                null
            }
        }
    }

    class Trusted(val id: String, val name: String, val hash: String)

    interface Listener {
        fun onChanged()
        fun onPending()
    }

    @Volatile
    var listener: Listener? = null

    @Volatile
    var running = false
        private set

    @Volatile
    var starting = false
        private set

    @Volatile
    var port = PORT
        private set

    @Volatile
    var deadline = 0L
        private set

    @Volatile
    var lastError = ""
        private set

    val pending = CopyOnWriteArrayList<Pending>()
    val pushes = CopyOnWriteArrayList<NotePush>()

    /** Hidup hanya untuk menerima catatan: daftar dan unduhan file ditolak. */
    @Volatile
    var notesOnly = false
        private set
    private val active = AtomicInteger(0)
    private val denied = ConcurrentHashMap<String, Long>()
    private var appCtx: Context? = null
    private var serverSocket: ServerSocket? = null
    private var pool = Executors.newCachedThreadPool()
    private var nsd: NsdManager? = null
    private var regListener: NsdManager.RegistrationListener? = null
    private val rnd = SecureRandom()

    fun activeCount(): Int = active.get()

    private fun changed() {
        listener?.onChanged()
    }

    private fun touch() {
        deadline = System.currentTimeMillis() + IDLE_MS
    }

    // ---------- folder yang dibagikan ----------

    /** Folder pilihan; null berarti seluruh Brankas. Disimpan agar tidak melebar sendiri setelah proses mati. */
    fun shareDir(ctx: Context): File? = Prefs.sp(ctx).getString(KEY_DIR, null)?.let { File(it) }

    fun shareLabel(ctx: Context): String = Prefs.sp(ctx).getString(KEY_LABEL, null) ?: "Brankas"

    fun scopeOf(ctx: Context, dir: File): ShareScope = ShareScope(dir, Vault.dir(ctx), ctx.filesDir.parentFile)

    private fun scope(ctx: Context): ShareScope = scopeOf(ctx, shareDir(ctx) ?: Vault.dir(ctx))

    fun setShare(ctx: Context, dir: File?, label: String) {
        val e = Prefs.sp(ctx).edit()
        if (dir == null || dir.canonicalFile == Vault.dir(ctx).canonicalFile) {
            e.remove(KEY_DIR).remove(KEY_LABEL)
        } else {
            e.putString(KEY_DIR, dir.canonicalPath).putString(KEY_LABEL, SyncId.clean(label, 80))
        }
        e.apply()
        changed()
    }

    // ---------- siklus hidup ----------

    @Synchronized
    fun start(ctx: Context, receiveOnly: Boolean = false) {
        if (running || starting) {
            // sumber penuh tidak pernah diturunkan; mode terima bisa dinaikkan jadi sumber penuh
            if (!receiveOnly && notesOnly) {
                notesOnly = false
                changed()
            }
            return
        }
        notesOnly = receiveOnly
        starting = true
        lastError = ""
        appCtx = ctx.applicationContext
        Thread {
            try {
                val ss = try {
                    ServerSocket(PORT)
                } catch (e: IOException) {
                    ServerSocket(0)
                }
                synchronized(this) {
                    serverSocket = ss
                    port = ss.localPort
                    running = true
                    starting = false
                    touch()
                }
                registerNsd()
                Thread { acceptLoop(ss) }.start()
                Thread { watchdog() }.start()
            } catch (e: Exception) {
                lastError = e.message ?: e.javaClass.simpleName
                starting = false
                running = false
            }
            changed()
        }.start()
    }

    @Synchronized
    fun stop() {
        val wasRunning = running
        running = false
        starting = false
        try {
            serverSocket?.close()
        } catch (e: Exception) {
        }
        serverSocket = null
        unregisterNsd()
        for (p in pending) p.resolve(false)
        pending.clear()
        for (p in pushes) p.resolve(null)
        pushes.clear()
        if (wasRunning) changed()
    }

    private fun watchdog() {
        while (running) {
            try {
                Thread.sleep(3000)
            } catch (e: InterruptedException) {
                return
            }
            if (running && active.get() == 0 && System.currentTimeMillis() > deadline) {
                stop()
                return
            }
        }
    }

    private fun acceptLoop(ss: ServerSocket) {
        while (running) {
            val s = try {
                ss.accept()
            } catch (e: Exception) {
                break
            }
            if (active.get() >= MAX_CONN) {
                try {
                    s.close()
                } catch (e: Exception) {
                }
                continue
            }
            active.incrementAndGet()
            pool.execute {
                try {
                    serve(s)
                } catch (e: Exception) {
                } finally {
                    active.decrementAndGet()
                    try {
                        s.close()
                    } catch (e: Exception) {
                    }
                }
            }
        }
        if (running) stop()
    }

    // ---------- NSD ----------

    private fun registerNsd() {
        val ctx = appCtx ?: return
        try {
            val mgr = ctx.getSystemService(Context.NSD_SERVICE) as NsdManager
            val si = NsdServiceInfo()
            si.serviceName = "OCS-" + SyncId.sid8(ctx) + "-" + SyncId.name(ctx).take(30)
            si.serviceType = SERVICE_TYPE
            si.port = port
            val l = object : NsdManager.RegistrationListener {
                override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
                override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
                override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {}
                override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {}
            }
            mgr.registerService(si, NsdManager.PROTOCOL_DNS_SD, l)
            nsd = mgr
            regListener = l
        } catch (e: Exception) {
        }
    }

    private fun unregisterNsd() {
        try {
            val l = regListener
            if (l != null) nsd?.unregisterService(l)
        } catch (e: Exception) {
        }
        regListener = null
    }

    // ---------- alamat ----------

    fun addresses(): List<String> {
        val out = ArrayList<String>()
        try {
            val en = NetworkInterface.getNetworkInterfaces() ?: return out
            while (en.hasMoreElements()) {
                val ni = en.nextElement()
                if (!ni.isUp || ni.isLoopback) continue
                val n = ni.name ?: ""
                if (n.startsWith("rmnet") || n.startsWith("ccmni") || n.startsWith("dummy") || n.startsWith("tun")) continue
                val ad = ni.inetAddresses
                while (ad.hasMoreElements()) {
                    val a = ad.nextElement()
                    if (a is Inet4Address && !a.isLoopbackAddress) {
                        val h = a.hostAddress
                        if (h != null) out.add(h)
                    }
                }
            }
        } catch (e: Exception) {
        }
        return out
    }

    // ---------- perangkat tepercaya ----------

    @Synchronized
    fun trusted(ctx: Context): List<Trusted> {
        val out = ArrayList<Trusted>()
        val f = File(ctx.filesDir, "sync.trust")
        if (!f.exists()) return out
        try {
            for (line in f.readLines()) {
                val p = line.split("\t")
                if (p.size >= 3) out.add(Trusted(p[0], p[1], p[2]))
            }
        } catch (e: Exception) {
        }
        return out
    }

    @Synchronized
    private fun writeTrust(ctx: Context, list: List<Trusted>) {
        try {
            val sb = StringBuilder()
            for (t in list) sb.append(t.id).append('\t').append(t.name).append('\t').append(t.hash).append('\n')
            File(ctx.filesDir, "sync.trust").writeText(sb.toString())
        } catch (e: Exception) {
        }
    }

    @Synchronized
    fun revoke(ctx: Context, id: String) {
        writeTrust(ctx, trusted(ctx).filter { it.id != id })
        changed()
    }

    @Synchronized
    private fun addTrust(ctx: Context, id: String, name: String, hash: String) {
        val list = trusted(ctx).filter { it.id != id }.toMutableList()
        list.add(Trusted(id, name.replace('\t', ' '), hash))
        writeTrust(ctx, list)
    }

    private fun verify(ctx: Context, id: String, token: String): Boolean {
        if (token.isEmpty()) return false
        val t = trusted(ctx).firstOrNull { it.id == id } ?: return false
        return MessageDigest.isEqual(
            t.hash.toByteArray(Charsets.UTF_8),
            SyncId.sha256Hex(token).toByteArray(Charsets.UTF_8)
        )
    }

    private fun newToken(): String {
        val b = ByteArray(24)
        rnd.nextBytes(b)
        val sb = StringBuilder()
        for (x in b) sb.append(String.format(Locale.US, "%02x", x.toInt() and 0xff))
        return sb.toString()
    }

    // ---------- layanan per sambungan ----------

    private fun okJson(): JSONObject = JSONObject().put("ok", true)
    private fun errJson(m: String): JSONObject = JSONObject().put("ok", false).put("err", m)

    private fun serve(s: Socket) {
        val ctx = appCtx ?: return
        s.tcpNoDelay = true
        s.soTimeout = 15000
        val ch = SecureChannel.open(s, true)
        val hello = ch.recvJson()
        if (hello.optString("op") != "hello") return
        val cid = SyncId.clean(hello.optString("id"), 64)
        val cname = SyncId.clean(hello.optString("name"), 40).ifEmpty { "HP lain" }
        if (cid.isEmpty()) return
        ch.sendJson(okJson().put("sid", SyncId.id(ctx)).put("sname", SyncId.name(ctx)).put("v", 3))

        ch.maxFrame = MAX_PUSH_BYTES + 200_000
        val auth = ch.recvJson()
        ch.maxFrame = 64 * 1024
        if (auth.optString("op") == "push") {
            receivePush(ctx, ch, cid, cname, auth.optString("data"))
            return
        }
        if (auth.optString("op") != "auth") return
        if (notesOnly) {
            ch.sendJson(errJson("HP ini hanya sedang menerima catatan"))
            return
        }
        if (auth.optBoolean("chat")) {
            val t = trusted(ctx).firstOrNull { it.id == cid }
            Chat.serve(ctx, ch, cid, cname, t?.hash, auth.optString("proof")) { touch() }
            return
        }
        touch()
        changed()
        try {
            serveVault(ctx, s, ch, cid, cname, auth)
        } finally {
            // active belum dikurangi di sini; layar Sinkron juga memperbarui diri tiap detik
            changed()
        }
    }

    private fun serveVault(ctx: Context, s: Socket, ch: SecureChannel, cid: String, cname: String, auth: JSONObject) {
        if (verify(ctx, cid, auth.optString("token"))) {
            ch.sendJson(okJson())
        } else {
            val last = denied[cid] ?: 0L
            if (System.currentTimeMillis() - last < 5000 || pending.size >= 3) {
                ch.sendJson(errJson("Sibuk, coba lagi sebentar"))
                return
            }
            val pd = Pending(cid, cname, ch.code)
            pending.add(pd)
            touch()
            listener?.onPending()
            changed()
            val allowed = pd.await(60000)
            pending.remove(pd)
            changed()
            if (!allowed) {
                denied[cid] = System.currentTimeMillis()
                ch.sendJson(errJson("Ditolak atau waktu habis"))
                return
            }
            val tok = newToken()
            addTrust(ctx, cid, cname, SyncId.sha256Hex(tok))
            ch.sendJson(okJson().put("token", tok))
        }

        s.soTimeout = 120000
        while (running) {
            val r = ch.recvJson()
            touch()
            if (notesOnly) return
            when (r.optString("op")) {
                "list" -> sendList(ctx, ch)
                "get" -> sendFile(ctx, ch, r)
                "thumb" -> sendThumb(ctx, ch, r)
                "bye" -> return
                else -> ch.sendJson(errJson("Perintah tidak dikenal"))
            }
        }
    }

    /** Kiriman catatan tidak memakai kepercayaan: setiap kiriman harus diterima pemilik HP. */
    private fun receivePush(ctx: Context, ch: SecureChannel, cid: String, cname: String, data: String) {
        val parsed = NotesTransfer.parse(data)
        val notes = parsed.notes
        if (notes == null || notes.isEmpty() || notes.size > MAX_PUSH_NOTES) {
            ch.sendJson(errJson(parsed.error ?: "Jumlah catatan tidak valid"))
            return
        }
        val last = denied[cid] ?: 0L
        if (System.currentTimeMillis() - last < 5000 || pushes.size >= 3) {
            ch.sendJson(errJson("Sibuk, coba lagi sebentar"))
            return
        }
        val push = NotePush(cname, ch.code, notes)
        pushes.add(push)
        touch()
        listener?.onPending()
        changed()
        val board = push.await(60000)
        pushes.remove(push)
        changed()
        if (board == null) {
            denied[cid] = System.currentTimeMillis()
            ch.sendJson(errJson("Ditolak atau waktu habis"))
            return
        }
        val added = NotesTransfer.apply(ctx, board, notes, false).first
        ch.sendJson(okJson().put("added", added).put("skipped", notes.size - added))
    }

    private fun sendList(ctx: Context, ch: SecureChannel) {
        val sc = scope(ctx)
        if (!sc.valid) {
            ch.sendJson(errJson("Folder yang dibagikan sudah tidak ada"))
            return
        }
        val arr = JSONArray()
        fun add(rel: String, f: File, src: String, tags: List<String>, coll: String, fav: Boolean) {
            arr.put(
                JSONObject()
                    .put("r", rel)
                    .put("n", f.name)
                    .put("s", f.length())
                    .put("m", f.lastModified())
                    .put("src", src)
                    .put("t", JSONArray(tags))
                    .put("c", coll)
                    .put("f", fav)
            )
        }
        if (sc.inVault) {
            for (e in Vault.listAll(ctx)) {
                if (sc.resolve(e.rel) != null) add(e.rel, e.file, e.source, e.tags, e.coll, e.fav)
            }
        } else {
            val label = shareLabel(ctx)
            for (f in sc.walk(MAX_LIST)) add(sc.relOf(f), f, label, emptyList(), "", false)
        }
        ch.sendJson(okJson().put("items", arr).put("label", shareLabel(ctx)).put("cut", !sc.inVault && arr.length() >= MAX_LIST))
    }

    private fun sendThumb(ctx: Context, ch: SecureChannel, r: JSONObject) {
        val sc = scope(ctx)
        val rel = r.optString("rel")
        val f = sc.resolve(rel)
        val t = if (f == null) null else VaultThumbs.get(ctx, f, if (sc.inVault) rel else "ext:" + f.path, r.optInt("size", 256))
        val bytes = if (t != null && t.length() < 1024 * 1024) t.readBytes() else null
        ch.sendJson(okJson().put("len", bytes?.size ?: 0))
        if (bytes != null) ch.sendBytes(bytes)
    }

    /** Protokol 2: bisa mulai dari posisi tertentu dan ditutup dengan SHA-256 seluruh file. */
    private fun sendFile(ctx: Context, ch: SecureChannel, r: JSONObject) {
        val f = scope(ctx).resolve(r.optString("rel"))
        if (f == null) {
            ch.sendJson(errJson("File tidak ditemukan"))
            return
        }
        val v2 = r.optInt("v") >= 2
        val size = f.length()
        val mtime = f.lastModified()
        var off = if (v2) r.optLong("off") else 0L
        if (off < 0 || off > size || r.optLong("size") != size || r.optLong("mtime") != mtime) off = 0L
        ch.sendJson(okJson().put("size", size).put("mtime", mtime).put("off", off))
        val sha = Resume.send(f, off, size) { buf, n ->
            ch.sendBytes(buf, n)
            touch()
        }
        if (v2) {
            if (f.length() != size || f.lastModified() != mtime) ch.sendJson(errJson("File sumber berubah"))
            else ch.sendJson(okJson().put("sha", sha))
        }
    }
}
