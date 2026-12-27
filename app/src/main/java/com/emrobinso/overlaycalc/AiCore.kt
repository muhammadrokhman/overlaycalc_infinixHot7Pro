package com.emrobinso.overlaycalc

/** Logika tab AI (murni, tanpa API Android). */

data class Provider(
    val name: String,
    val baseUrl: String = "",
    val builtIn: Boolean = false,
    val model: String = "",
    val apiKey: String = "",
    val contextWindow: Int = 8000,
    val maxTokens: Int = 1000,
    val lastN: Int = 20
)

data class ChatMessage(val fromUser: Boolean, val text: String)

data class Roleplay(
    val name: String,
    val role: String = "",
    val system: String = "",
    val docs: String = "",
    val memory: String = "",
    val ragOn: Boolean = false,
    val messages: List<ChatMessage> = emptyList()
)

class AiContext(
    val system: String,
    val memory: String,
    val rag: List<String>,
    val messages: List<ChatMessage>,
    val tokens: Int,
    val budget: Int,
    val dropped: Int
)

object AiCore {
    const val FREELLM = "freellmapi"

    /** Protokol API yang dipakai penyedia; custom dianggap kompatibel OpenAI. */
    enum class Api { ANTHROPIC, GOOGLE, OLLAMA, OPENAI }

    fun api(p: Provider): Api = when {
        !p.builtIn -> Api.OPENAI
        p.name == "Anthropic" -> Api.ANTHROPIC
        p.name == "Google" -> Api.GOOGLE
        p.name.startsWith("Ollama") -> Api.OLLAMA
        else -> Api.OPENAI
    }

    fun needsKey(p: Provider): Boolean = p.builtIn && api(p) != Api.OLLAMA

    private fun base(p: Provider) = p.baseUrl.trim().trimEnd('/')

    fun chatUrl(p: Provider): String = when (api(p)) {
        Api.ANTHROPIC -> base(p) + "/v1/messages"
        Api.GOOGLE -> base(p) + "/v1beta/models/" + p.model.trim().removePrefix("models/") + ":generateContent"
        Api.OLLAMA -> base(p) + "/api/chat"
        Api.OPENAI -> base(p) + "/chat/completions"
    }

    fun modelsUrl(p: Provider): String = when (api(p)) {
        Api.ANTHROPIC -> base(p) + "/v1/models"
        Api.GOOGLE -> base(p) + "/v1beta/models"
        Api.OLLAMA -> base(p) + "/api/tags"
        Api.OPENAI -> base(p) + "/models"
    }

    /** Host di HP sendiri / jaringan lokal (boleh memakai http tanpa enkripsi). */
    fun isLocalHost(host: String): Boolean {
        val h = host.lowercase().removePrefix("[").removeSuffix("]")
        if (h == "localhost" || h == "::1" || h.endsWith(".local")) return true
        val m = Regex("(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})").matchEntire(h) ?: return false
        val (a, b) = m.groupValues.drop(1).map { it.toInt() }
        return a == 127 || a == 10 || (a == 192 && b == 168) || (a == 172 && b in 16..31) || (a == 100 && b in 64..127)
    }

    /** null bila aman; selain itu pesan untuk pengguna. */
    fun urlProblem(url: String, hasKey: Boolean): String? {
        val u = try {
            java.net.URI(url)
        } catch (e: Exception) {
            return "Base URL tidak valid"
        }
        val host = u.host ?: return "Base URL tidak valid"
        return when (u.scheme?.lowercase()) {
            "https" -> null
            "http" -> if (hasKey && !isLocalHost(host)) "API key tidak dikirim lewat http ke internet. Pakai https" else null
            else -> "Base URL harus diawali http:// atau https://"
        }
    }

    /** Instruksi sistem gabungan: role, memori, dan hasil RAG. */
    fun systemPrompt(c: AiContext): String = listOf(
        c.system,
        if (c.memory.isEmpty()) "" else "Memori tentang pengguna:\n" + c.memory,
        if (c.rag.isEmpty()) "" else "Dokumen terkait:\n" + c.rag.joinToString("\n")
    ).filter { it.isNotBlank() }.joinToString("\n\n")

    /** Riwayat untuk API: diawali pesan pengguna, pesan berurutan dari pihak sama digabung. */
    fun turns(messages: List<ChatMessage>): List<ChatMessage> {
        val out = ArrayList<ChatMessage>()
        for (m in messages.dropWhile { !it.fromUser }) {
            val last = out.lastOrNull()
            if (last != null && last.fromUser == m.fromUser) {
                out[out.lastIndex] = last.copy(text = last.text + "\n\n" + m.text)
            } else {
                out.add(m)
            }
        }
        return out
    }

    fun defaultProviders(): List<Provider> = listOf(
        Provider("Anthropic", "https://api.anthropic.com", true, "claude-sonnet-5-6", contextWindow = 200_000),
        Provider("OpenAI", "https://api.openai.com/v1", true, contextWindow = 128_000),
        Provider("Google", "https://generativelanguage.googleapis.com", true, contextWindow = 128_000),
        Provider("OpenRouter", "https://openrouter.ai/api/v1", true, contextWindow = 128_000),
        Provider("Ollama (lokal)", "http://localhost:11434", true),
        Provider(FREELLM, "http://localhost:3001/api/v1", true, "auto", contextWindow = 32_000)
    )

    fun nameTaken(names: List<String>, name: String): Boolean =
        names.any { it.trim().equals(name.trim(), ignoreCase = true) }

    fun tokens(text: String): Int = (text.length + 3) / 4

    private val NAME_RE = Regex("\\bnama saya\\s+(?:adalah\\s+)?([^.,;!?\\n]+)", RegexOption.IGNORE_CASE)
    private val NOTE_RE = Regex("\\bingat\\s*:\\s*([^\\n]+)", RegexOption.IGNORE_CASE)

    /** Tambahkan memori dari "nama saya ..." atau "ingat: ...", tanpa baris ganda. */
    fun remember(memory: String, message: String): String {
        val lines = memory.split('\n').filter { it.isNotBlank() }.toMutableList()
        NAME_RE.find(message)?.let {
            val line = "Nama pengguna: " + it.groupValues[1].trim()
            lines.removeAll { l -> l.startsWith("Nama pengguna:") }
            lines.add(line)
        }
        NOTE_RE.find(message)?.let {
            val line = it.groupValues[1].trim()
            if (line.isNotEmpty() && line !in lines) lines.add(line)
        }
        return lines.joinToString("\n")
    }

    private fun words(s: String): Set<String> =
        s.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length > 2 }.toSet()

    /** RAG sederhana: 3 dokumen (satu baris) dengan kata sama terbanyak. */
    fun search(docs: String, query: String): List<String> {
        val q = words(query)
        return docs.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
            .map { it to words(it).count { w -> w in q } }
            .filter { it.second > 0 }
            .sortedByDescending { it.second }
            .take(3).map { it.first }
    }

    /**
     * Isi yang dikirim ke model. [draft] adalah pesan baru yang belum terkirim.
     * Pesan terlama dibuang bila melebihi contextWindow - maxTokens; pesan terbaru selalu ikut.
     */
    fun build(r: Roleplay, p: Provider, draft: String = ""): AiContext {
        // balasan simulasi dari versi lama tidak ikut dikirim ke model
        val history = r.messages.filterNot { !it.fromUser && it.text.startsWith("[Simulasi ") }
        val all = if (draft.isBlank()) history else history + ChatMessage(true, draft.trim())
        val system = listOf(if (r.role.isBlank()) "" else "Kamu adalah ${r.role}.", r.system)
            .filter { it.isNotBlank() }.joinToString("\n")
        val memory = r.memory.trim()
        val query = all.lastOrNull { it.fromUser }?.text ?: ""
        val rag = if (r.ragOn) search(r.docs, query) else emptyList()
        val fixed = tokens(system) + tokens(memory) + rag.sumOf { tokens(it) }
        val budget = maxOf(0, p.contextWindow - p.maxTokens)
        var sent = all.takeLast(maxOf(1, p.lastN))
        var total = fixed + sent.sumOf { tokens(it.text) }
        while (sent.size > 1 && total > budget) {
            total -= tokens(sent.first().text)
            sent = sent.drop(1)
        }
        return AiContext(system, memory, rag, sent, total, budget, all.size - sent.size)
    }

    /** Tambahkan pesan pengguna beserta memorinya; balasan diisi oleh AiClient. */
    fun ask(r: Roleplay, text: String): Roleplay {
        val t = text.trim()
        if (t.isEmpty()) return r
        return r.copy(messages = r.messages + ChatMessage(true, t), memory = remember(r.memory, t))
    }
}
