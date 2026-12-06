package com.emrobinso.overlaycalc

import android.content.Context
import android.webkit.MimeTypeMap
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Server HTTP sederhana untuk membagikan satu folder ke browser di jaringan yang sama.
 * Hanya hidup di mode rahasia: dihentikan oleh SecretHost.dispose().
 * Tanpa token; perlindungan utama = persetujuan perangkat baru (bisa dimatikan).
 * Lalu lintas HTTP biasa, tidak terenkripsi.
 */
object ShareServer {
    const val PORT = 8088
    private const val IDLE_MS = 30 * 60 * 1000L
    private const val MAX_CONN = 8
    private const val MAX_UPLOAD = 8L * 1024 * 1024 * 1024
    private const val MAX_LOG = 500
    private const val UPLOAD_DIR = "Masuk"

    class LogEntry(val time: Long, val ip: String, val action: String, val path: String, val bytes: Long, val result: String)

    class Pending(val ip: String) {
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

    @Volatile
    var root: File? = null

    @Volatile
    var rootLabel = ""

    @Volatile
    var allowUpload = false

    @Volatile
    var approveNew = true

    val log = CopyOnWriteArrayList<LogEntry>()
    val pending = CopyOnWriteArrayList<Pending>()
    private val approved = ConcurrentHashMap.newKeySet<String>()
    private val blocked = ConcurrentHashMap.newKeySet<String>()
    private val denied = ConcurrentHashMap<String, Long>()
    private val active = AtomicInteger(0)
    private var appCtx: Context? = null
    private var serverSocket: ServerSocket? = null
    private var pool: ExecutorService? = null

    fun approvedList(): List<String> = approved.toList().sorted()

    private fun changed() {
        listener?.onChanged()
    }

    private fun touch() {
        deadline = System.currentTimeMillis() + IDLE_MS
    }

    /** Alamat IPv4 perangkat ini (Wi-Fi atau hotspot). */
    fun addresses(): List<String> {
        val out = ArrayList<String>()
        try {
            val ifs = NetworkInterface.getNetworkInterfaces()
            while (ifs != null && ifs.hasMoreElements()) {
                val ni = ifs.nextElement()
                if (!ni.isUp || ni.isLoopback) continue
                val en = ni.inetAddresses
                while (en.hasMoreElements()) {
                    val a = en.nextElement()
                    if (a is Inet4Address && !a.isLoopbackAddress) {
                        out.add("http://${a.hostAddress}:$port")
                    }
                }
            }
        } catch (e: Exception) {
        }
        return out
    }

    // ---------- siklus hidup ----------

    @Synchronized
    fun start(ctx: Context): Boolean {
        if (running || starting) return true
        if (root == null) return false
        starting = true
        lastError = ""
        appCtx = ctx.applicationContext
        trimLogFile()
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
                    pool = Executors.newCachedThreadPool()
                    running = true
                    starting = false
                    touch()
                }
                addLog("-", "SERVER", rootLabel, 0, "hidup port ${ss.localPort}")
                Thread { acceptLoop(ss) }.start()
                Thread { watchdog() }.start()
            } catch (e: Exception) {
                lastError = e.message ?: e.javaClass.simpleName
                starting = false
                running = false
            }
            changed()
        }.start()
        return true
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
        try {
            pool?.shutdownNow()
        } catch (e: Exception) {
        }
        pool = null
        for (p in pending) p.resolve(false)
        pending.clear()
        approved.clear()
        blocked.clear()
        denied.clear()
        if (wasRunning) addLog("-", "SERVER", rootLabel, 0, "berhenti")
        changed()
    }

    private fun watchdog() {
        while (running) {
            try {
                Thread.sleep(10000)
            } catch (e: InterruptedException) {
                return
            }
            if (running && active.get() == 0 && System.currentTimeMillis() > deadline) {
                addLog("-", "SERVER", rootLabel, 0, "berhenti otomatis (tidak dipakai)")
                stop()
                return
            }
        }
    }

    private fun acceptLoop(ss: ServerSocket) {
        while (running) {
            val s: Socket = try {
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
            val ex = pool
            if (ex == null) {
                try {
                    s.close()
                } catch (e: Exception) {
                }
                continue
            }
            active.incrementAndGet()
            try {
                ex.execute {
                    try {
                        handle(s)
                    } catch (e: Exception) {
                    } finally {
                        try {
                            s.close()
                        } catch (e: Exception) {
                        }
                        active.decrementAndGet()
                    }
                }
            } catch (e: Exception) {
                active.decrementAndGet()
                try {
                    s.close()
                } catch (e2: Exception) {
                }
            }
        }
    }

    // ---------- log ----------

    private fun logFile(): File? = appCtx?.let { File(it.filesDir, "server.log") }

    private fun trimLogFile() {
        try {
            val f = logFile() ?: return
            if (f.exists() && f.length() > 256 * 1024) f.delete()
        } catch (e: Exception) {
        }
    }

    fun addLog(ip: String, action: String, path: String, bytes: Long, result: String) {
        val e = LogEntry(System.currentTimeMillis(), ip, action, path, bytes, result)
        log.add(e)
        while (log.size > MAX_LOG) log.removeAt(0)
        try {
            val f = logFile()
            if (f != null) {
                val t = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(e.time))
                f.appendText("$t\t$ip\t$action\t${path.replace('\t', ' ')}\t$bytes\t$result\n")
            }
        } catch (ex: Exception) {
        }
        changed()
    }

    fun clearLog() {
        log.clear()
        try {
            logFile()?.delete()
        } catch (e: Exception) {
        }
        changed()
    }

    // ---------- persetujuan ----------

    fun resolvePending(p: Pending, ok: Boolean) {
        if (ok) approved.add(p.ip) else denied[p.ip] = System.currentTimeMillis()
        addLog(p.ip, "AKSES", "", 0, if (ok) "diizinkan" else "ditolak")
        p.resolve(ok)
        pending.remove(p)
        changed()
    }

    fun block(ip: String) {
        approved.remove(ip)
        blocked.add(ip)
        addLog(ip, "AKSES", "", 0, "diblokir")
        changed()
    }

    private fun authorize(ip: String): Boolean {
        if (ip in blocked) return false
        if (!approveNew || ip == "127.0.0.1" || ip == "::1" || ip in approved) return true
        val d = denied[ip]
        if (d != null && System.currentTimeMillis() - d < 60_000L) return false
        var p: Pending? = null
        var created = false
        synchronized(pending) {
            p = pending.firstOrNull { it.ip == ip }
            if (p == null) {
                p = Pending(ip)
                pending.add(p!!)
                created = true
            }
        }
        val pd = p!!
        if (created) {
            changed()
            listener?.onPending()
        }
        val ok = pd.await(45_000L)
        if (!ok && pending.contains(pd)) {
            pending.remove(pd)
            denied[ip] = System.currentTimeMillis()
            changed()
        }
        return ok
    }

    // ---------- HTTP ----------

    private class Req(val method: String, val path: String, val query: Map<String, String>, val headers: Map<String, String>)

    private fun readLine(ins: InputStream, limit: Int): String? {
        val sb = StringBuilder()
        while (true) {
            val b = ins.read()
            if (b < 0) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) break
            if (b != '\r'.code) sb.append(b.toChar())
            if (sb.length > limit) return null
        }
        return sb.toString()
    }

    private fun readRequest(ins: InputStream): Req? {
        val first = readLine(ins, 4096) ?: return null
        val parts = first.split(' ')
        if (parts.size < 2) return null
        val headers = HashMap<String, String>()
        var total = 0
        while (true) {
            val line = readLine(ins, 8192) ?: return null
            if (line.isEmpty()) break
            total += line.length
            if (total > 32 * 1024 || headers.size > 60) return null
            val k = line.indexOf(':')
            if (k > 0) headers[line.substring(0, k).trim().lowercase()] = line.substring(k + 1).trim()
        }
        val target = parts[1]
        val q = target.indexOf('?')
        val path = if (q >= 0) target.substring(0, q) else target
        val query = HashMap<String, String>()
        if (q >= 0) {
            for (kv in target.substring(q + 1).split('&')) {
                if (kv.isEmpty()) continue
                val e = kv.indexOf('=')
                try {
                    if (e < 0) {
                        query[URLDecoder.decode(kv, "UTF-8")] = ""
                    } else {
                        query[URLDecoder.decode(kv.substring(0, e), "UTF-8")] = URLDecoder.decode(kv.substring(e + 1), "UTF-8")
                    }
                } catch (ex: Exception) {
                }
            }
        }
        return Req(parts[0].uppercase(), path, query, headers)
    }

    private fun handle(s: Socket) {
        s.soTimeout = 20000
        val ins = BufferedInputStream(s.getInputStream(), 16 * 1024)
        val outs = s.getOutputStream()
        val ip = s.inetAddress?.hostAddress ?: "?"
        val req = readRequest(ins)
        if (req == null) {
            sendText(outs, 400, "Bad Request", "Permintaan tidak valid")
            return
        }
        touch()
        if (!authorize(ip)) {
            addLog(ip, req.method, req.path, 0, "ditolak")
            sendText(outs, 403, "Forbidden", "Akses ditolak")
            return
        }
        touch()
        val base = root
        if (base == null) {
            sendText(outs, 503, "Service Unavailable", "Folder belum dipilih")
            return
        }
        try {
            when {
                req.method == "GET" && req.path == "/" -> serveList(outs, ip, base, req.query["p"] ?: "")
                req.method == "GET" && req.path == "/f" -> serveFile(outs, ip, base, req)
                req.method == "POST" && req.path == "/u" -> receive(ins, outs, ip, base, req)
                else -> sendText(outs, 404, "Not Found", "Tidak ditemukan")
            }
        } catch (e: IOException) {
            addLog(ip, req.method, req.path, 0, "terputus")
        }
        touch()
    }

    private fun safe(base: File, rel: String): File? {
        if (rel.indexOf('\u0000') >= 0) return null
        return try {
            val b = base.canonicalFile
            val f = File(b, rel.trimStart('/')).canonicalFile
            if (f == b || f.path.startsWith(b.path + File.separator)) f else null
        } catch (e: Exception) {
            null
        }
    }

    private fun relOf(base: File, f: File): String {
        return try {
            val b = base.canonicalFile
            if (f == b) "" else f.relativeTo(b).path
        } catch (e: Exception) {
            ""
        }
    }

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    private fun esc(s: String): String =
        s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;")

    private fun write(outs: OutputStream, status: Int, reason: String, headers: List<Pair<String, String>>, body: ByteArray?) {
        val sb = StringBuilder()
        sb.append("HTTP/1.1 ").append(status).append(' ').append(reason).append("\r\n")
        sb.append("Connection: close\r\n")
        sb.append("X-Content-Type-Options: nosniff\r\n")
        sb.append("Cache-Control: no-store\r\n")
        for ((k, v) in headers) sb.append(k).append(": ").append(v).append("\r\n")
        sb.append("\r\n")
        outs.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
        if (body != null) outs.write(body)
        outs.flush()
    }

    private fun sendText(outs: OutputStream, status: Int, reason: String, text: String) {
        try {
            val b = text.toByteArray(Charsets.UTF_8)
            write(
                outs, status, reason,
                listOf("Content-Type" to "text/plain; charset=utf-8", "Content-Length" to b.size.toString()), b
            )
        } catch (e: Exception) {
        }
    }

    private fun serveList(outs: OutputStream, ip: String, base: File, rel: String) {
        val dir = safe(base, rel)
        if (dir == null || !dir.isDirectory) {
            addLog(ip, "LIST", rel, 0, "tidak ada")
            sendText(outs, 404, "Not Found", "Folder tidak ditemukan")
            return
        }
        val curRel = relOf(base, dir)
        val kids = dir.listFiles()?.toList() ?: emptyList()
        val dirs = kids.filter { it.isDirectory }.sortedBy { it.name.lowercase() }
        val files = kids.filter { it.isFile }.sortedBy { it.name.lowercase() }
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        val sb = StringBuilder()
        sb.append("<!doctype html><html><head><meta charset=utf-8><meta name=viewport content='width=device-width,initial-scale=1'>")
        sb.append("<title>Berkas</title><style>")
        sb.append("body{font:15px sans-serif;margin:16px;background:#fafafa;color:#222}a{color:#0b57d0;text-decoration:none}")
        sb.append("table{border-collapse:collapse;width:100%}td{padding:6px 8px;border-bottom:1px solid #ddd}")
        sb.append(".s{color:#777;white-space:nowrap;text-align:right}#drop{border:2px dashed #999;border-radius:8px;padding:14px;margin:12px 0}")
        sb.append("</style></head><body>")
        sb.append("<h3>").append(esc(rootLabel)).append(" / ").append(esc(curRel)).append("</h3>")
        if (curRel.isNotEmpty()) {
            val up = relOf(base, dir.parentFile ?: dir)
            sb.append("<p><a href=\"/?p=").append(enc(up)).append("\">&larr; naik</a></p>")
        }
        if (allowUpload) {
            sb.append("<div id=drop>Seret file ke sini, atau <input type=file id=fi multiple>")
            sb.append("<pre id=st></pre><small>File masuk ke folder &quot;$UPLOAD_DIR&quot;.</small></div>")
        }
        sb.append("<table>")
        for (d in dirs) {
            val r = relOf(base, d)
            sb.append("<tr><td>&#128193; <a href=\"/?p=").append(enc(r)).append("\">").append(esc(d.name)).append("</a></td><td class=s></td><td class=s></td></tr>")
        }
        for (f in files) {
            val r = relOf(base, f)
            sb.append("<tr><td><a href=\"/f?p=").append(enc(r)).append("\">").append(esc(f.name)).append("</a></td>")
            sb.append("<td class=s>").append(esc(FileOps.formatSize(f.length()))).append("</td>")
            sb.append("<td class=s><a href=\"/f?dl=1&p=").append(enc(r)).append("\">&#11015;</a> ")
            sb.append(esc(fmt.format(Date(f.lastModified())))).append("</td></tr>")
        }
        if (dirs.isEmpty() && files.isEmpty()) sb.append("<tr><td>(kosong)</td></tr>")
        sb.append("</table>")
        if (allowUpload) {
            sb.append("<script>")
            sb.append("var fi=document.getElementById('fi'),dr=document.getElementById('drop'),st=document.getElementById('st');")
            sb.append("function up(l,i){if(i>=l.length){setTimeout(function(){location.reload()},700);return}")
            sb.append("var f=l[i],x=new XMLHttpRequest();x.open('POST','/u?name='+encodeURIComponent(f.name));")
            sb.append("x.upload.onprogress=function(e){if(e.lengthComputable)st.textContent=f.name+' '+Math.round(e.loaded*100/e.total)+'%'};")
            sb.append("x.onload=function(){st.textContent=f.name+': '+(x.status==200?'selesai':'gagal '+x.status);up(l,i+1)};")
            sb.append("x.onerror=function(){st.textContent=f.name+': gagal';up(l,i+1)};x.send(f)}")
            sb.append("fi.onchange=function(){up(fi.files,0)};")
            sb.append("dr.ondragover=function(e){e.preventDefault()};dr.ondrop=function(e){e.preventDefault();up(e.dataTransfer.files,0)};")
            sb.append("</script>")
        }
        sb.append("</body></html>")
        val b = sb.toString().toByteArray(Charsets.UTF_8)
        write(
            outs, 200, "OK",
            listOf(
                "Content-Type" to "text/html; charset=utf-8",
                "Content-Length" to b.size.toString(),
                "Content-Security-Policy" to "default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; connect-src 'self'"
            ), b
        )
        addLog(ip, "LIST", curRel.ifEmpty { "/" }, 0, "200")
    }

    private fun mimeOf(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }

    private fun inlineOk(mime: String): Boolean =
        (mime.startsWith("image/") && mime != "image/svg+xml") || mime.startsWith("video/") ||
            mime.startsWith("audio/") || mime == "text/plain" || mime == "application/pdf"

    private fun asciiName(n: String): String {
        val sb = StringBuilder()
        for (c in n) sb.append(if (c.code in 32..126 && c != '"' && c != '\\') c else '_')
        return sb.toString()
    }

    private fun serveFile(outs: OutputStream, ip: String, base: File, req: Req) {
        val rel = req.query["p"] ?: ""
        val f = safe(base, rel)
        if (f == null || !f.isFile) {
            addLog(ip, "GET", rel, 0, "tidak ada")
            sendText(outs, 404, "Not Found", "File tidak ditemukan")
            return
        }
        val len = f.length()
        var start = 0L
        var end = len - 1
        var partial = false
        val rg = req.headers["range"]
        if (rg != null && rg.startsWith("bytes=") && len > 0) {
            val spec = rg.substring(6).substringBefore(',').trim()
            val dash = spec.indexOf('-')
            if (dash >= 0) {
                val a = spec.substring(0, dash).trim()
                val b = spec.substring(dash + 1).trim()
                try {
                    if (a.isEmpty()) {
                        val n = b.toLong()
                        start = (len - n).coerceAtLeast(0)
                    } else {
                        start = a.toLong()
                        if (b.isNotEmpty()) end = b.toLong().coerceAtMost(len - 1)
                    }
                    partial = true
                } catch (e: Exception) {
                    partial = false
                }
            }
            if (partial && (start > end || start >= len)) {
                write(outs, 416, "Range Not Satisfiable", listOf("Content-Range" to "bytes */$len", "Content-Length" to "0"), null)
                addLog(ip, "GET", rel, 0, "416")
                return
            }
        }
        val mime = mimeOf(f.name)
        val dl = req.query["dl"] == "1" || !inlineOk(mime)
        val shownMime = if (inlineOk(mime)) mime else "application/octet-stream"
        val h = ArrayList<Pair<String, String>>()
        h.add("Content-Type" to shownMime)
        h.add("Accept-Ranges" to "bytes")
        h.add("Content-Length" to (end - start + 1).coerceAtLeast(0).toString())
        if (partial) h.add("Content-Range" to "bytes $start-$end/$len")
        h.add(
            "Content-Disposition" to
                (if (dl) "attachment" else "inline") + "; filename=\"" + asciiName(f.name) + "\"; filename*=UTF-8''" + enc(f.name)
        )
        h.add("Content-Security-Policy" to "sandbox; default-src 'none'")
        write(outs, if (partial) 206 else 200, if (partial) "Partial Content" else "OK", h, null)
        var sent = 0L
        try {
            RandomAccessFile(f, "r").use { raf ->
                raf.seek(start)
                val buf = ByteArray(64 * 1024)
                var left = end - start + 1
                while (left > 0) {
                    val n = raf.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                    if (n < 0) break
                    outs.write(buf, 0, n)
                    left -= n
                    sent += n
                    if (!running) break
                }
            }
            outs.flush()
            addLog(ip, "GET", rel, sent, if (partial) "206" else "200")
        } catch (e: IOException) {
            addLog(ip, "GET", rel, sent, "terputus")
        }
    }

    private fun receive(ins: InputStream, outs: OutputStream, ip: String, base: File, req: Req) {
        if (!allowUpload) {
            addLog(ip, "UNGGAH", "", 0, "tidak diizinkan")
            sendText(outs, 403, "Forbidden", "Unggah tidak diaktifkan")
            return
        }
        val len = req.headers["content-length"]?.toLongOrNull() ?: -1L
        if (len < 0) {
            sendText(outs, 411, "Length Required", "Content-Length wajib")
            return
        }
        if (len > MAX_UPLOAD) {
            addLog(ip, "UNGGAH", "", 0, "terlalu besar")
            sendText(outs, 413, "Payload Too Large", "Terlalu besar")
            return
        }
        val b = try {
            base.canonicalFile
        } catch (e: Exception) {
            base
        }
        val dir = File(b, UPLOAD_DIR)
        dir.mkdirs()
        if (!dir.isDirectory) {
            sendText(outs, 500, "Error", "Folder tujuan tidak bisa dibuat")
            return
        }
        var name = Vault.sanitize(File(req.query["name"] ?: "").name)
        if (name.isBlank()) name = "unggahan"
        val target = FileOps.uniqueTarget(dir, name)
        var got = 0L
        try {
            FileOutputStream(target).use { fo ->
                val buf = ByteArray(64 * 1024)
                while (got < len) {
                    val n = ins.read(buf, 0, minOf(buf.size.toLong(), len - got).toInt())
                    if (n < 0) break
                    fo.write(buf, 0, n)
                    got += n
                    if (!running) break
                }
            }
        } catch (e: IOException) {
            try {
                target.delete()
            } catch (e2: Exception) {
            }
            addLog(ip, "UNGGAH", name, got, "gagal")
            sendText(outs, 507, "Insufficient Storage", "Gagal menulis")
            return
        }
        if (got != len) {
            try {
                target.delete()
            } catch (e: Exception) {
            }
            addLog(ip, "UNGGAH", name, got, "tidak lengkap")
            sendText(outs, 400, "Bad Request", "Tidak lengkap")
            return
        }
        try {
            val ctx = appCtx
            if (ctx != null) {
                val vd = Vault.dir(ctx).canonicalFile
                if (target.canonicalPath.startsWith(vd.path + File.separator)) {
                    val rel = target.canonicalFile.relativeTo(vd).path
                    Vault.record(ctx, rel, "Server", "", System.currentTimeMillis())
                }
            }
        } catch (e: Exception) {
        }
        addLog(ip, "UNGGAH", target.name, got, "200")
        sendText(outs, 200, "OK", "OK")
    }
}
