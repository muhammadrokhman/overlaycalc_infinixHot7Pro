package com.emrobinso.overlaycalc

import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Panggilan API tab AI. Objek tunggal supaya balasan tetap tersimpan walau
 * panel ditutup atau tab diganti saat menunggu.
 */
object AiClient {
    private const val MAX_BYTES = 4_000_000

    /** Nama roleplay yang sedang menunggu balasan. */
    var busy by mutableStateOf<String?>(null)
        private set
    var connecting by mutableStateOf(false)
        private set

    /** Naik setiap kali satu permintaan chat selesai. */
    var version by mutableStateOf(0)
        private set
    var error = ""
        private set
    var failedDraft: String? = null

    private val main = Handler(Looper.getMainLooper())

    private class Call {
        @Volatile var cancelled = false
        @Volatile var connection: HttpURLConnection? = null
    }

    private var current: Call? = null

    private class HttpError(val code: Int, message: String) : IOException(message)

    private fun check(p: Provider, url: String): String? = when {
        p.baseUrl.isBlank() -> "Isi Base URL"
        AiCore.needsKey(p) && p.apiKey.isBlank() -> "Isi API key di sub tab Model"
        else -> AiCore.urlProblem(url, p.apiKey.isNotBlank())
    }

    /** Kirim pesan. Mengembalikan pesan kesalahan bila tidak bisa dimulai, null bila berjalan. */
    fun send(store: AiStore, data: AiData, p: Provider, r: Roleplay, draft: String): String? {
        if (busy != null) return "Masih menunggu balasan sebelumnya"
        if (p.model.isBlank()) return "Isi ID model di sub tab Model"
        check(p, AiCore.chatUrl(p))?.let { return it }
        if (p.contextWindow <= p.maxTokens) return "Context window harus lebih besar dari maks. token"

        val asked = AiCore.ask(r, draft)
        store.save(AiData(data.providers, data.provider, data.roleplays.map { if (it.name == r.name) asked else it }, data.roleplay))
        val context = AiCore.build(asked, p)
        val call = Call()
        current = call
        busy = r.name
        error = ""
        Thread {
            var reply: String? = null
            var problem = ""
            try {
                reply = withFallback(p) { chat(it, context, call) }
            } catch (e: Exception) {
                problem = describe(p, e)
            }
            main.post { finish(store, r.name, draft, call, reply, problem) }
        }.start()
        return null
    }

    fun cancel() {
        val call = current ?: return
        call.cancelled = true
        // disconnect bisa memblokir, jadi jangan di thread utama
        Thread { call.connection?.disconnect() }.start()
    }

    private fun finish(store: AiStore, name: String, draft: String, call: Call, reply: String?, problem: String) {
        val data = store.load()
        val roleplays = data.roleplays.map { r ->
            if (r.name != name) {
                r
            } else if (reply != null && !call.cancelled) {
                r.copy(messages = r.messages + ChatMessage(false, reply))
            } else if (r.messages.lastOrNull()?.fromUser == true) {
                // gagal atau dibatalkan: pesan dikembalikan ke kolom tulis
                r.copy(messages = r.messages.dropLast(1))
            } else {
                r
            }
        }
        store.save(AiData(data.providers, data.provider, roleplays, data.roleplay))
        val failed = reply == null || call.cancelled
        error = if (call.cancelled) "Dibatalkan" else problem
        failedDraft = if (failed) draft else null
        current = null
        busy = null
        version++
    }

    /** Uji koneksi sekaligus ambil daftar model. */
    fun models(p: Provider, done: (List<String>, String) -> Unit) {
        val problem = check(p, AiCore.modelsUrl(p))
        if (problem != null) return done(emptyList(), problem)
        connecting = true
        Thread {
            var found = emptyList<String>()
            val result = try {
                found = withFallback(p) { listModels(it) }
                "Terhubung ke ${p.name}: ${found.size} model"
            } catch (e: Exception) {
                describe(p, e)
            }
            main.post {
                connecting = false
                done(found, result)
            }
        }.start()
    }

    /** freellmapi: bila .../api/v1 tidak dilayani, coba .../v1 (alamat di dokumentasinya). */
    private fun <T> withFallback(p: Provider, run: (Provider) -> T): T {
        val url = p.baseUrl.trim().trimEnd('/')
        return try {
            run(p)
        } catch (e: Exception) {
            val wrongPath = e is org.json.JSONException || (e is HttpError && e.code in listOf(404, 405))
            if (p.name != AiCore.FREELLM || !url.endsWith("/api/v1") || !wrongPath) throw e
            run(p.copy(baseUrl = url.removeSuffix("/api/v1") + "/v1"))
        }
    }

    private fun describe(p: Provider, e: Exception): String = when (e) {
        is HttpError -> "Gagal (HTTP ${e.code}): ${e.message}"
        is org.json.JSONException -> "Balasan server tidak dikenali. Cek Base URL"
        is java.net.ConnectException ->
            "Tidak bisa terhubung ke ${p.baseUrl}. localhost berarti HP ini sendiri; bila server di komputer, pakai IP komputer"
        is java.net.SocketTimeoutException -> "Waktu habis menunggu server"
        else -> "Gagal: ${e.message ?: e.javaClass.simpleName}"
    }

    private fun request(p: Provider, url: String, body: JSONObject?, call: Call?): JSONObject {
        val c = URL(url).openConnection() as HttpURLConnection
        call?.connection = c
        try {
            c.connectTimeout = 15_000
            c.readTimeout = 120_000
            // jangan ikuti pengalihan: API key bisa terbawa ke server lain
            c.instanceFollowRedirects = false
            c.setRequestProperty("Accept", "application/json")
            if (p.apiKey.isNotBlank()) when (AiCore.api(p)) {
                AiCore.Api.ANTHROPIC -> c.setRequestProperty("x-api-key", p.apiKey)
                AiCore.Api.GOOGLE -> c.setRequestProperty("x-goog-api-key", p.apiKey)
                else -> c.setRequestProperty("Authorization", "Bearer " + p.apiKey)
            }
            if (AiCore.api(p) == AiCore.Api.ANTHROPIC) c.setRequestProperty("anthropic-version", "2023-06-01")
            if (call?.cancelled == true) throw IOException("Dibatalkan")
            if (body != null) {
                c.requestMethod = "POST"
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
            val code = c.responseCode
            if (code !in 200..299) {
                val raw = c.errorStream?.use { read(it) } ?: ""
                val detail = try {
                    val err = JSONObject(raw).get("error")
                    if (err is JSONObject) err.optString("message") else err.toString()
                } catch (e: Exception) {
                    raw
                }
                throw HttpError(code, detail.take(200).ifBlank { c.responseMessage ?: "" })
            }
            return JSONObject(c.inputStream.use { read(it) })
        } finally {
            c.disconnect()
        }
    }

    private fun read(input: InputStream): String {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            out.write(buffer, 0, n)
            if (out.size() > MAX_BYTES) throw IOException("Balasan terlalu besar")
        }
        return out.toString("UTF-8")
    }

    private fun message(role: String, text: String) = JSONObject().put("role", role).put("content", text)

    private fun chat(p: Provider, c: AiContext, call: Call): String {
        val system = AiCore.systemPrompt(c)
        val turns = AiCore.turns(c.messages)
        val api = AiCore.api(p)
        val body = JSONObject()
        val list = JSONArray()
        if (api == AiCore.Api.GOOGLE) {
            for (m in turns) list.put(
                JSONObject().put("role", if (m.fromUser) "user" else "model")
                    .put("parts", JSONArray().put(JSONObject().put("text", m.text)))
            )
            body.put("contents", list).put("generationConfig", JSONObject().put("maxOutputTokens", p.maxTokens))
            if (system.isNotEmpty()) body.put(
                "systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system)))
            )
        } else {
            if (system.isNotEmpty() && api != AiCore.Api.ANTHROPIC) list.put(message("system", system))
            for (m in turns) list.put(message(if (m.fromUser) "user" else "assistant", m.text))
            body.put("model", p.model.trim()).put("messages", list)
            when (api) {
                AiCore.Api.ANTHROPIC -> {
                    body.put("max_tokens", p.maxTokens)
                    if (system.isNotEmpty()) body.put("system", system)
                }
                AiCore.Api.OLLAMA -> body.put("stream", false)
                    .put("options", JSONObject().put("num_predict", p.maxTokens))
                else -> {
                    body.put("stream", false)
                    // model OpenAI baru menolak max_tokens
                    body.put(if (p.builtIn && p.name == "OpenAI") "max_completion_tokens" else "max_tokens", p.maxTokens)
                }
            }
        }

        val o = request(p, AiCore.chatUrl(p), body, call)
        val text = when (api) {
            AiCore.Api.ANTHROPIC -> texts(o.getJSONArray("content"))
            AiCore.Api.GOOGLE -> texts(
                o.getJSONArray("candidates").getJSONObject(0).getJSONObject("content").getJSONArray("parts")
            )
            AiCore.Api.OLLAMA -> o.getJSONObject("message").getString("content")
            AiCore.Api.OPENAI -> {
                val m = o.getJSONArray("choices").getJSONObject(0).getJSONObject("message")
                if (m.isNull("content")) "" else m.getString("content")
            }
        }.trim()
        if (text.isEmpty()) throw IOException("Balasan kosong. Coba naikkan maks. token jawaban")
        return text
    }

    private fun texts(parts: JSONArray): String =
        (0 until parts.length()).joinToString("") { parts.getJSONObject(it).optString("text") }

    private fun listModels(p: Provider): List<String> {
        val o = request(p, AiCore.modelsUrl(p), null, null)
        val google = AiCore.api(p) == AiCore.Api.GOOGLE
        val array = o.getJSONArray(if (google || AiCore.api(p) == AiCore.Api.OLLAMA) "models" else "data")
        return (0 until array.length()).map {
            val m = array.getJSONObject(it)
            m.optString("id").ifEmpty { m.optString("name") }.removePrefix("models/")
        }.filter { it.isNotEmpty() }
    }
}
