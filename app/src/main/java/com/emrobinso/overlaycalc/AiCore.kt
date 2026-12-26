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
    fun defaultProviders(): List<Provider> = listOf(
        Provider("Anthropic", "https://api.anthropic.com", true, "claude-sonnet-5-6", contextWindow = 200_000),
        Provider("OpenAI", "https://api.openai.com/v1", true, contextWindow = 128_000),
        Provider("Google", "https://generativelanguage.googleapis.com", true, contextWindow = 128_000),
        Provider("OpenRouter", "https://openrouter.ai/api/v1", true, contextWindow = 128_000),
        Provider("Ollama (lokal)", "http://localhost:11434", true)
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
        val all = if (draft.isBlank()) r.messages else r.messages + ChatMessage(true, draft.trim())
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

    /** Balasan simulasi: aplikasi tidak memanggil API mana pun. */
    fun simulate(r: Roleplay, p: Provider): String {
        val c = build(r, p)
        val last = c.messages.lastOrNull { it.fromUser }?.text?.take(80) ?: ""
        return "[Simulasi ${p.name}${if (p.model.isBlank()) "" else " · ${p.model}"}] " +
            "${r.role.ifBlank { r.name }} menerima ${c.messages.size} pesan (±${c.tokens} token). " +
            "Pesan terakhir: \"$last\""
    }

    fun send(r: Roleplay, p: Provider, text: String): Roleplay {
        val t = text.trim()
        if (t.isEmpty()) return r
        val withUser = r.copy(messages = r.messages + ChatMessage(true, t), memory = remember(r.memory, t))
        return withUser.copy(messages = withUser.messages + ChatMessage(false, simulate(withUser, p)))
    }
}
