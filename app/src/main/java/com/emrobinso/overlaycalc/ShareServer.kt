package com.emrobinso.overlaycalc

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.webkit.MimeTypeMap
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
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
import java.util.UUID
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
    private const val MAX_CONN = 16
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

    /** Catatan yang dipilih pemilik HP untuk ditampilkan di browser; hanya disimpan di memori. */
    @Volatile
    var notes: List<NotesTransfer.Note> = emptyList()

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
        notes = emptyList()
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

    private fun isLocalIp(ip: String): Boolean {
        try {
            val ifs = NetworkInterface.getNetworkInterfaces()
            while (ifs != null && ifs.hasMoreElements()) {
                val en = ifs.nextElement().inetAddresses
                while (en.hasMoreElements()) {
                    if (en.nextElement().hostAddress == ip) return true
                }
            }
        } catch (e: Exception) {
        }
        return false
    }

    private fun authorize(ip: String, strict: Boolean): Boolean {
        if (ip in blocked) return false
        if ((!strict && !approveNew) || ip == "127.0.0.1" || ip == "::1" || ip in approved || isLocalIp(ip)) return true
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
        // pengecekan pesan berkala tidak boleh membuat server hidup selamanya
        val polling = req.path == "/chat/poll"
        if (!polling) touch()
        if (!authorize(ip, req.path == "/chat" || req.path.startsWith("/chat/"))) {
            addLog(ip, req.method, req.path, 0, "ditolak")
            sendText(outs, 403, "Forbidden", "Akses ditolak")
            return
        }
        if (!polling) touch()
        val base = root
        if (base == null) {
            sendText(outs, 503, "Service Unavailable", "Folder belum dipilih")
            return
        }
        try {
            when {
                req.method == "GET" && req.path == "/chat" -> serveChat(outs, ip, req)
                req.method == "GET" && req.path == "/chat/poll" -> chatPoll(outs, ip, req)
                req.method == "POST" && req.path == "/chat/send" -> chatSend(ins, outs, ip, req)
                req.method == "GET" && req.path == "/" -> serveList(outs, ip, base, req.query["p"] ?: "")
                req.method == "GET" && req.path == "/f" -> serveFile(outs, ip, base, req)
                req.method == "GET" && req.path == "/t" -> serveThumb(outs, ip, base, req)
                req.method == "GET" && req.path == "/n" -> serveNotes(outs, ip)
                req.method == "POST" && req.path == "/u" -> receive(ins, outs, ip, base, req)
                else -> sendText(outs, 404, "Not Found", "Tidak ditemukan")
            }
        } catch (e: IOException) {
            addLog(ip, req.method, req.path, 0, "terputus")
        }
        if (!polling) touch()
    }

    // ---------- chat ----------

    private val COOKIE = Regex("(?:^|;\\s*)chat=([0-9a-f]{32})(?:;|$)")

    private fun chatId(req: Req): String? = COOKIE.find(req.headers["cookie"] ?: "")?.groupValues?.get(1)

    private fun sendJson(outs: OutputStream, o: JSONObject) {
        val b = o.toString().toByteArray(Charsets.UTF_8)
        write(outs, 200, "OK", listOf("Content-Type" to "application/json; charset=utf-8", "Content-Length" to b.size.toString()), b)
    }

    /** Identitas browser yang boleh dilihat anggota lain; kuki aslinya tetap rahasia. */
    private fun webAuthor(id: String): String = "web-" + SyncId.sha256Hex(id).take(16)

    private fun serveChat(outs: OutputStream, ip: String, req: Req) {
        val id = chatId(req) ?: UUID.randomUUID().toString().replace("-", "")
        val b = CHAT_PAGE.toByteArray(Charsets.UTF_8)
        write(
            outs, 200, "OK",
            listOf(
                "Content-Type" to "text/html; charset=utf-8",
                "Content-Length" to b.size.toString(),
                "Set-Cookie" to "chat=$id; Path=/chat; Max-Age=31536000; HttpOnly; SameSite=Strict",
                "Content-Security-Policy" to "default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; connect-src 'self'"
            ), b
        )
        addLog(ip, "CHAT", "", 0, "200")
    }

    private fun chatPoll(outs: OutputStream, ip: String, req: Req) {
        val ctx = appCtx ?: return
        val id = chatId(req)
        if (id == null) {
            sendText(outs, 400, "Bad Request", "Buka /chat dulu")
            return
        }
        val me = webAuthor(id)
        Chat.sawMember(me, "Browser $ip")
        val store = Chat.store(ctx)
        val room = store.self
        val sessions = JSONArray()
        for (s in store.sessions().filter { it.room == room }) {
            sessions.put(JSONObject().put("i", s.id).put("t", s.title))
        }
        val all = store.messages(room, req.query["s"] ?: "")
        val byId = all.associateBy { it.id }
        val arr = JSONArray()
        for (m in all.takeLast(100)) {
            val o = JSONObject().put("i", m.id).put("w", m.time).put("me", m.by == me).put("n", m.name)
                .put("x", m.text).put("ed", m.editor).put("r", m.reply)
            byId[m.reply]?.let { o.put("rq", it.name + ": " + it.text.take(120)) }
            arr.put(o)
        }
        sendJson(outs, JSONObject().put("s", sessions).put("m", arr))
    }

    private fun chatSend(ins: InputStream, outs: OutputStream, ip: String, req: Req) {
        val ctx = appCtx ?: return
        val id = chatId(req)
        val len = req.headers["content-length"]?.toIntOrNull() ?: -1
        // header khusus: halaman situs lain tidak bisa mengirimnya tanpa izin CORS
        if (id == null || req.headers["x-chat"] != "1" || len < 1 || len > 16 * 1024) {
            sendText(outs, 400, "Bad Request", "Pesan tidak valid")
            return
        }
        val buf = ByteArray(len)
        var got = 0
        while (got < len) {
            val n = ins.read(buf, got, len - got)
            if (n < 0) break
            got += n
        }
        if (got != len) {
            sendText(outs, 400, "Bad Request", "Tidak lengkap")
            return
        }
        val op = try {
            Chat.opFrom(JSONObject(String(buf, Charsets.UTF_8)))
        } catch (e: org.json.JSONException) {
            null
        }
        val store = Chat.store(ctx)
        val ok = op != null && op.kind in listOf("s", "m", "e") &&
            store.apply(store.self, op, webAuthor(id), "Browser $ip")
        sendText(outs, if (ok) 200 else 400, if (ok) "OK" else "Bad Request", if (ok) "OK" else "Ditolak")
    }

    private val CHAT_PAGE = """<!doctype html><html><head><meta charset=utf-8><meta name=viewport content='width=device-width,initial-scale=1'>
<title>Chat</title><style>
body{font:15px sans-serif;margin:0;background:#fafafa;color:#222;display:flex;flex-direction:column;height:100vh;height:100dvh}
[hidden]{display:none!important}
#top{display:flex;gap:8px;align-items:center;padding:8px 12px;border-bottom:1px solid #ddd}#top a{color:#0b57d0;text-decoration:none}
#ses{flex:1;min-width:0;padding:4px}#st,#mode{color:#777;font-size:12px}#st{padding:0 12px}
#pin{padding:6px 12px;background:#fff3cd;font-size:12px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;cursor:pointer}
#list{flex:1;overflow-y:auto;padding:8px 12px;display:flex;flex-direction:column;gap:6px}
.b{flex-shrink:0;max-width:80%;padding:7px 10px;border-radius:10px;background:#e8e8e8;align-self:flex-start;-webkit-user-select:none;user-select:none;-webkit-touch-callout:none}
.b.me{align-self:flex-end;background:#0b57d0;color:#fff}.b small{display:block;opacity:.65;font-size:10px;margin-top:2px}
.q{font-size:12px;opacity:.7;max-height:2.6em;line-height:1.3em;overflow:hidden;border-left:2px solid;padding-left:6px}
.x{line-height:1.4em;max-height:7em;overflow-y:auto;white-space:pre-wrap;word-break:break-word}
#mode{display:flex;gap:8px;padding:4px 12px}#mode span{flex:1;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
form{display:flex;gap:6px;padding:8px;border-top:1px solid #ddd}textarea{flex:1;font:15px sans-serif;padding:6px;resize:none}button{padding:0 16px;min-height:32px}
.ov{position:fixed;inset:0;background:#0009;display:flex;align-items:center;justify-content:center}
.card{background:#fff;color:#222;border-radius:12px;padding:12px;width:240px;display:flex;flex-direction:column;gap:6px}.card button{min-height:40px}
</style></head><body>
<div id=top><a href="/">&larr;</a><select id=ses></select><button id=new type=button>Sesi baru</button></div>
<div id=st></div><div id=pin hidden></div>
<div id=list></div>
<div id=mode hidden><span></span><button type=button id=cancel>&#10005;</button></div>
<form id=f><textarea id=t rows=2 maxlength=2000 placeholder="Tulis pesan…"></textarea><button>Kirim</button></form>
<script>
var cur='',last='',lastSes='',lastN=0,busy=false,asked=false,mode=null,msgs=[],sessions=[],pins={};
try{pins=JSON.parse(localStorage.getItem('pins'))||{}}catch(e){}
function g(i){return document.getElementById(i)}
function el(tag,cls,text){var e=document.createElement(tag);if(cls)e.className=cls;if(text!=null)e.textContent=text;return e}
function rid(){return Array.from(crypto.getRandomValues(new Uint8Array(16)),function(b){return ('0'+b.toString(16)).slice(-2)}).join('')}
function post(o){return fetch('/chat/send',{method:'POST',headers:{'X-Chat':'1'},body:JSON.stringify(o)}).then(function(r){if(!r.ok)throw r.status;poll()}).catch(function(e){g('st').textContent='gagal dikirim';throw e})}
function menu(title,items){var ov=el('div','ov'),c=el('div','card');c.appendChild(el('b',null,title));
 items.forEach(function(it){var b=el('button',null,it[0]);b.type='button';b.onclick=function(){ov.remove();it[1]()};c.appendChild(b)});
 ov.onclick=function(e){if(e.target==ov)ov.remove()};ov.appendChild(c);document.body.appendChild(ov)}
function setMode(m){if(mode&&mode.k=='e')g('t').value='';mode=m;g('mode').hidden=!m;
 if(m){g('mode').firstChild.textContent=m.k=='e'?'Mengedit pesan':'Balas '+m.m.n+': '+m.m.x;if(m.k=='e')g('t').value=m.m.x;g('t').focus()}}
function copy(x){var a=el('textarea');a.value=x;document.body.appendChild(a);a.select();document.execCommand('copy');a.remove();g('st').textContent='disalin'}
function hold(d,m){var timer=null,x=0,y=0;
 function open(){clearTimeout(timer);if(document.querySelector('.ov'))return;menu(m.x.slice(0,60),[
  ['Salin',function(){copy(m.x)}],
  [pins[m.i]?'Lepas sematan':'Sematkan',function(){if(pins[m.i])delete pins[m.i];else pins[m.i]=1;try{localStorage.setItem('pins',JSON.stringify(pins))}catch(e){}last='';draw()}],
  ['Balas',function(){setMode({k:'r',m:m})}],['Edit',function(){setMode({k:'e',m:m})}]])}
 d.oncontextmenu=function(e){e.preventDefault();open()};
 d.ontouchstart=function(e){x=e.touches[0].clientX;y=e.touches[0].clientY;clearTimeout(timer);timer=setTimeout(open,550)};
 d.ontouchmove=function(e){if(Math.abs(e.touches[0].clientX-x)+Math.abs(e.touches[0].clientY-y)>10)clearTimeout(timer)};
 d.ontouchend=d.ontouchcancel=function(){clearTimeout(timer)}}
function draw(){
 var s=cur+JSON.stringify(msgs);if(s==last)return;last=s;
 var box=g('list'),top=box.scrollTop,grew=msgs.length!=lastN;lastN=msgs.length;box.innerHTML='';var nodes={},pinned=[];
 msgs.forEach(function(m){var d=el('div',m.me?'b me':'b');if(!m.me)d.appendChild(el('small',null,m.n));
  if(m.r){var q=el('div','q',m.rq||'pesan tidak ada');q.onclick=function(){if(nodes[m.r])nodes[m.r].scrollIntoView()};d.appendChild(q)}
  d.appendChild(el('div','x',m.x));
  d.appendChild(el('small',null,new Date(m.w).toLocaleString()+(m.ed?' · diedit '+m.ed:'')+(pins[m.i]?' · 📌':'')));
  hold(d,m);nodes[m.i]=d;if(pins[m.i])pinned.push(m);box.appendChild(d)});
 var p=g('pin');p.hidden=!pinned.length;if(pinned.length){var z=pinned[pinned.length-1];p.textContent='📌 '+z.x;p.onclick=function(){nodes[z.i].scrollIntoView()}}
 box.scrollTop=grew?box.scrollHeight:top}
function pick(id){cur=id;last='';lastN=0;msgs=[];setMode(null);g('ses').value=id;draw();poll()}
function newSession(){var id=rid();post({k:'s',s:id,t:'Sesi '+new Date().toLocaleString()}).then(function(){busy=false;pick(id)},function(){})}
function poll(){
 if(busy)return;busy=true;var want=cur;
 fetch('/chat/poll?s='+want).then(function(r){if(!r.ok)throw r.status;return r.json()}).then(function(j){
  if(want!=cur)return;sessions=j.s;var key=JSON.stringify(j.s);
  if(key!=lastSes){lastSes=key;g('ses').innerHTML='';j.s.forEach(function(s){var o=el('option',null,s.t);o.value=s.i;g('ses').appendChild(o)});g('ses').value=cur}
  g('st').textContent='';msgs=j.m;draw();
  if(!asked){asked=true;var items=[];if(j.s.length)items.push(['Lanjutkan: '+j.s[0].t,function(){pick(j.s[0].i)}]);items.push(['Chat sesi baru',newSession]);menu('Tersambung',items)}})
 .catch(function(){g('st').textContent='tidak tersambung'}).then(function(){busy=false;if(want!=cur)poll()})}
g('ses').onchange=function(){pick(g('ses').value)};
g('new').onclick=newSession;
g('cancel').onclick=function(){setMode(null)};
g('f').onsubmit=function(e){e.preventDefault();var v=g('t').value;if(!v.trim())return;
 if(!cur){g('st').textContent='pilih atau buat sesi dulu';return}
 var o=mode&&mode.k=='e'?{k:'e',s:cur,i:mode.m.i,x:v}:{k:'m',s:cur,i:rid(),x:v,r:mode?mode.m.i:''};
 post(o).then(function(){setMode(null);g('t').value=''},function(){})};
g('t').onkeydown=function(e){if(e.key=='Enter'&&!e.shiftKey){e.preventDefault();g('f').requestSubmit()}};
poll();setInterval(poll,3000);
</script></body></html>"""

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
        if (headers.none { it.first == "Cache-Control" }) sb.append("Cache-Control: no-store\r\n")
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

    private fun typeCode(f: File): Int {
        if (f.isDirectory) return 0
        return when (f.extension.lowercase()) {
            "jpg", "jpeg", "png", "webp", "gif", "bmp" -> 1
            "mp4", "mkv", "3gp", "webm", "mov", "avi", "m4v" -> 2
            "mp3", "m4a", "aac", "wav", "ogg", "flac", "opus" -> 3
            "txt", "md", "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "csv", "rtf", "json", "xml", "html", "htm" -> 4
            else -> 5
        }
    }

    private val PAGE_JS = """
var D=__DATA__,UPOK=__UP__;
var st={v:0,so:0,ft:-1,ps:50,pg:0,q:''};
try{var s0=JSON.parse(localStorage.getItem('ocv')||'{}');['v','so','ft','ps'].forEach(function(k){if(k in s0)st[k]=s0[k]})}catch(e){}
function sv(){try{localStorage.setItem('ocv',JSON.stringify({v:st.v,so:st.so,ft:st.ft,ps:st.ps}))}catch(e){}}
function $(i){return document.getElementById(i)}
function fz(n){if(n<1024)return n+' B';if(n<1048576)return (n/1024).toFixed(1)+' KB';if(n<1073741824)return (n/1048576).toFixed(1)+' MB';return (n/1073741824).toFixed(2)+' GB'}
function pad(n){return n<10?'0'+n:''+n}
function fd(t){var d=new Date(t);return d.getFullYear()+'-'+pad(d.getMonth()+1)+'-'+pad(d.getDate())+' '+pad(d.getHours())+':'+pad(d.getMinutes())}
function lc(a,b){a=a.toLowerCase();b=b.toLowerCase();return a<b?-1:a>b?1:0}
function cmp(a,b){
 if(a.d!=b.d)return a.d?-1:1;
 var r=0;
 switch(st.so){
  case 0:r=lc(a.n,b.n);break;
  case 1:r=-lc(a.n,b.n);break;
  case 2:r=b.m-a.m;break;
  case 3:r=a.m-b.m;break;
  case 4:r=b.s-a.s;break;
  case 5:r=a.s-b.s;break;
  default:r=(a.t-b.t)||lc(a.n,b.n)}
 return r}
var ICON=['\uD83D\uDCC1','\uD83D\uDDBC','\uD83C\uDFAC','\uD83C\uDFB5','\uD83D\uDCC4','\u25AB'];
function href(it){return it.d?'/?p='+encodeURIComponent(it.r):'/f?p='+encodeURIComponent(it.r)}
function render(){
 var q=st.q.toLowerCase();
 var L=D.filter(function(it){return (st.ft<0||it.t==st.ft)&&(!q||it.n.toLowerCase().indexOf(q)>=0)});
 L.sort(cmp);
 var n=L.length,ps=st.ps,pc=ps>0?Math.max(1,Math.ceil(n/ps)):1;
 if(st.pg>=pc)st.pg=pc-1;if(st.pg<0)st.pg=0;
 var P=ps>0?L.slice(st.pg*ps,(st.pg+1)*ps):L;
 var box=$('list');box.innerHTML='';
 var cols=st.v==1?3:st.v==2?5:0;
 if(cols){box.className='grid';box.style.gridTemplateColumns='repeat('+cols+',1fr)'}else{box.className='';box.style.gridTemplateColumns=''}
 if(!P.length){var e=document.createElement('p');e.textContent=n?'':'(kosong)';box.appendChild(e)}
 P.forEach(function(it){
  var a=document.createElement('a');a.href=href(it);
  if(cols){
   a.className='cell';
   var th=document.createElement('div');th.className='th';
   if(it.t==1||it.t==2){var im=document.createElement('img');im.loading='lazy';im.src='/t?p='+encodeURIComponent(it.r);
    im.onerror=function(){th.textContent=ICON[it.t];im.remove()};th.appendChild(im)}else{th.textContent=ICON[it.t]}
   a.appendChild(th);
   var nm=document.createElement('div');nm.className='nm';nm.textContent=it.n;a.appendChild(nm);
   box.appendChild(a)
  }else{
   var r=document.createElement('div');r.className='row';
   a.textContent=ICON[it.t]+' '+it.n;r.appendChild(a);
   var m=document.createElement('span');m.className='s';m.textContent=(it.d?'':fz(it.s)+'  ')+fd(it.m);r.appendChild(m);
   if(!it.d){var dl=document.createElement('a');dl.href='/f?dl=1&p='+encodeURIComponent(it.r);dl.textContent=' \u2B07';r.appendChild(dl)}
   box.appendChild(r)
  }
 });
 $('pi').textContent=(n?('Hal '+(st.pg+1)+'/'+pc):'')+'  \u00B7  '+n+' item';
 $('pgbar').style.display=(pc>1||n>25)?'flex':'none';
 ['v0','v1','v2'].forEach(function(id,i){$(id).className=(st.v==i)?'on':''});
}
function go(p){st.pg=p;render();window.scrollTo(0,0)}
function init(){
 $('so').value=st.so;$('ft').value=st.ft;$('ps').value=st.ps;
 $('q').oninput=function(){st.q=this.value;st.pg=0;render()};
 $('so').onchange=function(){st.so=+this.value;st.pg=0;sv();render()};
 $('ft').onchange=function(){st.ft=+this.value;st.pg=0;sv();render()};
 $('ps').onchange=function(){st.ps=+this.value;st.pg=0;sv();render()};
 $('v0').onclick=function(){st.v=0;st.pg=0;sv();render()};
 $('v1').onclick=function(){st.v=1;st.pg=0;sv();render()};
 $('v2').onclick=function(){st.v=2;st.pg=0;sv();render()};
 $('p0').onclick=function(){go(0)};$('pp').onclick=function(){go(st.pg-1)};
 $('pn').onclick=function(){go(st.pg+1)};$('pl').onclick=function(){go(1e9)};
 if(UPOK){
  var fi=$('fi'),dr=$('drop'),us=$('st');
  function up(l,i){if(i>=l.length){setTimeout(function(){location.reload()},700);return}
   var f=l[i],x=new XMLHttpRequest();x.open('POST','/u?name='+encodeURIComponent(f.name));
   x.upload.onprogress=function(e){if(e.lengthComputable)us.textContent=f.name+' '+Math.round(e.loaded*100/e.total)+'%'};
   x.onload=function(){us.textContent=f.name+': '+(x.status==200?'selesai':'gagal '+x.status);up(l,i+1)};
   x.onerror=function(){us.textContent=f.name+': gagal';up(l,i+1)};x.send(f)}
  fi.onchange=function(){up(fi.files,0)};
  dr.ondragover=function(e){e.preventDefault()};dr.ondrop=function(e){e.preventDefault();up(e.dataTransfer.files,0)};
 }
 render()}
init();
"""

    private fun serveList(outs: OutputStream, ip: String, base: File, rel: String) {
        val dir = safe(base, rel)
        if (dir == null || !dir.isDirectory) {
            addLog(ip, "LIST", rel, 0, "tidak ada")
            sendText(outs, 404, "Not Found", "Folder tidak ditemukan")
            return
        }
        val curRel = relOf(base, dir)
        val kids = dir.listFiles()?.toList() ?: emptyList()
        val arr = JSONArray()
        for (f in kids) {
            if (!f.isDirectory && !f.isFile) continue
            val o = JSONObject()
            o.put("n", f.name)
            o.put("d", f.isDirectory)
            o.put("s", if (f.isFile) f.length() else 0L)
            o.put("m", f.lastModified())
            o.put("t", typeCode(f))
            o.put("r", relOf(base, f))
            arr.put(o)
        }
        val data = arr.toString().replace("<", "\\u003c").replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")
        val sb = StringBuilder()
        sb.append("<!doctype html><html><head><meta charset=utf-8><meta name=viewport content='width=device-width,initial-scale=1'>")
        sb.append("<title>Berkas</title><style>")
        sb.append("body{font:15px sans-serif;margin:12px;background:#fafafa;color:#222}a{color:#0b57d0;text-decoration:none}")
        sb.append(".bar{display:flex;flex-wrap:wrap;gap:6px;margin:8px 0}.bar input,.bar select,.bar button,.pg button{font:14px sans-serif;padding:5px 8px}")
        sb.append(".bar button.on{background:#0b57d0;color:#fff}.row{padding:6px 4px;border-bottom:1px solid #ddd;display:flex;gap:8px;align-items:baseline}")
        sb.append(".row>a:first-child{flex:1;word-break:break-all}.s{color:#777;white-space:nowrap;font-size:13px}")
        sb.append(".grid{display:grid;gap:8px}.cell{display:block;color:#222}.th{aspect-ratio:1;background:#e8e8e8;border-radius:6px;display:flex;align-items:center;justify-content:center;font-size:28px;overflow:hidden}")
        sb.append(".th img{width:100%;height:100%;object-fit:cover}.nm{font-size:12px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;margin-top:2px}")
        sb.append(".pg{display:none;gap:8px;align-items:center;justify-content:center;margin:14px 0}")
        sb.append("#drop{border:2px dashed #999;border-radius:8px;padding:12px;margin:10px 0}")
        sb.append("</style></head><body>")
        sb.append("<h3>").append(esc(rootLabel)).append(" / ").append(esc(curRel)).append("</h3>")
        sb.append("<p><a href=\"/chat\">&#128172; Chat dengan pemilik HP</a></p>")
        if (notes.isNotEmpty()) sb.append("<p><a href=\"/n\">&#128221; Catatan dibagikan (").append(notes.size).append(")</a></p>")
        if (curRel.isNotEmpty()) {
            val up = relOf(base, dir.parentFile ?: dir)
            sb.append("<p><a href=\"/?p=").append(enc(up)).append("\">&larr; naik</a></p>")
        }
        if (allowUpload) {
            sb.append("<div id=drop>Seret file ke sini, atau <input type=file id=fi multiple>")
            sb.append("<pre id=st></pre><small>File masuk ke folder &quot;$UPLOAD_DIR&quot;.</small></div>")
        }
        sb.append("<div class=bar><input id=q placeholder='Cari nama…'>")
        sb.append("<select id=ft><option value=-1>Semua tipe</option><option value=0>Folder</option><option value=1>Gambar</option>")
        sb.append("<option value=2>Video</option><option value=3>Audio</option><option value=4>Dokumen</option><option value=5>Lainnya</option></select>")
        sb.append("<select id=so><option value=0>Nama A-Z</option><option value=1>Nama Z-A</option><option value=2>Terbaru</option>")
        sb.append("<option value=3>Terlama</option><option value=4>Terbesar</option><option value=5>Terkecil</option><option value=6>Tipe</option></select>")
        sb.append("<button id=v0>&#9776;</button><button id=v1>&#9638;3</button><button id=v2>&#9638;5</button>")
        sb.append("<select id=ps><option value=25>25/hal</option><option value=50>50/hal</option><option value=100>100/hal</option><option value=200>200/hal</option><option value=0>Semua</option></select></div>")
        sb.append("<div id=list></div>")
        sb.append("<div class=pg id=pgbar><button id=p0>&#9198;</button><button id=pp>&lsaquo;</button><span id=pi></span><button id=pn>&rsaquo;</button><button id=pl>&#9197;</button></div>")
        sb.append("<script>").append(PAGE_JS.replace("__DATA__", data).replace("__UP__", if (allowUpload) "true" else "false")).append("</script>")
        sb.append("</body></html>")
        val b = sb.toString().toByteArray(Charsets.UTF_8)
        write(
            outs, 200, "OK",
            listOf(
                "Content-Type" to "text/html; charset=utf-8",
                "Content-Length" to b.size.toString(),
                "Content-Security-Policy" to "default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; connect-src 'self'; img-src 'self'"
            ), b
        )
        addLog(ip, "LIST", curRel.ifEmpty { "/" }, 0, "200")
    }

    private fun serveNotes(outs: OutputStream, ip: String) {
        val list = notes
        val sb = StringBuilder()
        sb.append("<!doctype html><html><head><meta charset=utf-8><meta name=viewport content='width=device-width,initial-scale=1'>")
        sb.append("<title>Catatan</title><style>body{font:15px sans-serif;margin:12px;background:#fafafa;color:#222}")
        sb.append("pre{white-space:pre-wrap;word-break:break-word;background:#eee;border-radius:6px;padding:10px}</style></head><body>")
        sb.append("<p><a href=\"/\">&larr; berkas</a></p>")
        if (list.isEmpty()) sb.append("<p>(tidak ada catatan yang dibagikan)</p>")
        for (n in list) {
            sb.append("<h3>").append(esc(n.title.ifEmpty { NotesTransfer.defaultTitle(n.text) })).append("</h3>")
            sb.append("<pre>").append(esc(n.text)).append("</pre>")
        }
        sb.append("</body></html>")
        val b = sb.toString().toByteArray(Charsets.UTF_8)
        write(
            outs, 200, "OK",
            listOf(
                "Content-Type" to "text/html; charset=utf-8",
                "Content-Length" to b.size.toString(),
                "Content-Security-Policy" to "default-src 'none'; style-src 'unsafe-inline'"
            ), b
        )
        addLog(ip, "CATATAN", "/n", b.size.toLong(), "200")
    }

    private fun serveThumb(outs: OutputStream, ip: String, base: File, req: Req) {
        val rel = req.query["p"] ?: ""
        val f = safe(base, rel)
        if (f == null || !f.isFile) {
            sendText(outs, 404, "Not Found", "Tidak ada")
            return
        }
        val code = typeCode(f)
        var bmp: Bitmap? = null
        try {
            if (code == 1) {
                val o = BitmapFactory.Options()
                o.inJustDecodeBounds = true
                BitmapFactory.decodeFile(f.path, o)
                var sample = 1
                while (o.outWidth / (sample * 2) >= 320 && o.outHeight / (sample * 2) >= 320) sample *= 2
                val o2 = BitmapFactory.Options()
                o2.inSampleSize = sample
                bmp = BitmapFactory.decodeFile(f.path, o2)
            } else if (code == 2) {
                val r = MediaMetadataRetriever()
                try {
                    r.setDataSource(f.path)
                    bmp = r.getFrameAtTime(0)
                } finally {
                    try {
                        r.release()
                    } catch (e: Exception) {
                    }
                }
            }
        } catch (e: Throwable) {
            bmp = null
        }
        if (bmp == null) {
            sendText(outs, 404, "Not Found", "Tanpa pratinjau")
            return
        }
        var out = bmp
        val m = maxOf(bmp.width, bmp.height)
        if (m > 320) {
            val sc = 320f / m
            out = Bitmap.createScaledBitmap(bmp, maxOf(1, (bmp.width * sc).toInt()), maxOf(1, (bmp.height * sc).toInt()), true)
            if (out !== bmp) bmp.recycle()
        }
        val bos = ByteArrayOutputStream()
        out.compress(Bitmap.CompressFormat.JPEG, 75, bos)
        out.recycle()
        val bytes = bos.toByteArray()
        write(
            outs, 200, "OK",
            listOf(
                "Content-Type" to "image/jpeg",
                "Content-Length" to bytes.size.toString(),
                "Cache-Control" to "private, max-age=300"
            ), bytes
        )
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
