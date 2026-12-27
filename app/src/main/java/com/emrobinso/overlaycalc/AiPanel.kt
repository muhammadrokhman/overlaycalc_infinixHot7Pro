package com.emrobinso.overlaycalc

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Tab AI: Model, Roleplay, Chat, Context. Balasan diambil langsung dari API penyedia. */
class AiPanel(ctx: Context, p: Palette, focusable: (Boolean) -> Unit) : ComposePanel(ctx, p, focusable) {

    private val store = AiStore(ctx)
    private val sp = Prefs.sp(ctx)
    private var data by mutableStateOf(store.load())
    private var tab by mutableStateOf(sp.getInt("ai_tab", 0).coerceIn(0, 3))
    private var message by mutableStateOf("")
    private var confirm by mutableStateOf<Pair<String, () -> Unit>?>(null)
    private var models by mutableStateOf(emptyList<String>())
    private var providerOpen by mutableStateOf(false)
    private var newName by mutableStateOf("")
    private var newUrl by mutableStateOf("")
    private var newRoleplay by mutableStateOf("")
    private var draft by mutableStateOf(sp.getString("ai_draft", "") ?: "")

    private val provider get() = data.providers.firstOrNull { it.name == data.provider } ?: data.providers.first()
    private val roleplay get() = data.roleplays.firstOrNull { it.name == data.roleplay } ?: data.roleplays.first()

    override fun handleBack(): Boolean {
        if (confirm != null) { confirm = null; return true }
        if (tab != 0) { select(0); return true }
        return false
    }

    private fun select(i: Int) {
        endInput()
        message = ""
        tab = i
        sp.edit().putInt("ai_tab", i).apply()
    }

    private fun commit(
        providers: List<Provider> = data.providers, pv: String = data.provider,
        roleplays: List<Roleplay> = data.roleplays, rp: String = data.roleplay
    ) {
        data = AiData(providers, pv, roleplays, rp)
        store.save(data)
    }

    private fun edit(p: Provider) = commit(providers = data.providers.map { if (it.name == p.name) p else it })
    private fun edit(r: Roleplay) = commit(roleplays = data.roleplays.map { if (it.name == r.name) r else it })

    private fun updateDraft(v: String) {
        draft = v
        sp.edit().putString("ai_draft", v).apply()
    }

    @Composable
    override fun Body() {
        // balasan datang dari thread lain (bisa saat tab ini sempat ditutup)
        LaunchedEffect(AiClient.version) {
            data = store.load()
            if (AiClient.error.isNotEmpty()) message = AiClient.error
            AiClient.failedDraft?.let {
                if (draft.isBlank()) updateDraft(it)
                AiClient.failedDraft = null
            }
        }
        val names = listOf("Model" to "🧩", "Roleplay" to "🎭", "Chat" to "💬", "Context" to "📄")
        Box(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                if (message.isNotEmpty()) Note(message)
                Box(Modifier.weight(1f).fillMaxWidth().padding(4.dp)) {
                    when (tab) {
                        0 -> Model()
                        1 -> Roleplays()
                        2 -> Chat()
                        else -> ContextView()
                    }
                }
                NavigationBar(Modifier.height(56.dp), windowInsets = WindowInsets(0, 0, 0, 0)) {
                    names.forEachIndexed { i, (name, icon) ->
                        NavigationBarItem(
                            selected = tab == i,
                            onClick = { select(i) },
                            icon = { Text(icon, fontSize = 14.sp) },
                            label = { Text(name, fontSize = 10.sp) }
                        )
                    }
                }
            }
            confirm?.let { (text, yes) -> Confirm(text, { confirm = null }) { confirm = null; yes() } }
        }
    }

    @Composable
    private fun Screen(content: @Composable ColumnScope.() -> Unit) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(5.dp),
            content = content
        )
    }

    @Composable
    private fun Chips(content: @Composable RowScope.() -> Unit) {
        Row(
            Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            content = content
        )
    }

    @Composable
    private fun Number(title: String, value: Int, onChange: (Int) -> Unit) {
        Note(title)
        Field(if (value == 0) "" else value.toString(), title, { s ->
            onChange(s.filter { it.isDigit() }.take(8).toIntOrNull() ?: 0)
        }, number = true)
    }

    // ---------- Model ----------

    @Composable
    private fun Model() = Screen {
        val pv = provider
        Note("Penyedia")
        Chip("${pv.name} ${if (providerOpen) "▲" else "▼"}", true) { providerOpen = !providerOpen }
        if (providerOpen) data.providers.forEach { x ->
            Chip(x.name, x.name == pv.name) {
                endInput()
                providerOpen = false
                models = emptyList()
                message = ""
                commit(pv = x.name)
            }
        }
        if (!pv.builtIn) Chip("Hapus penyedia ini") {
            confirm = "Hapus penyedia \"${pv.name}\"?" to {
                commit(providers = data.providers.filter { it.name != pv.name }, pv = "Anthropic")
            }
        }
        key(pv.name) {
            Note("Base URL")
            Field(pv.baseUrl, "Base URL", { edit(provider.copy(baseUrl = it)) })
            Note("Model")
            Field(pv.model, "ID model", { edit(provider.copy(model = it)) })
            Note("API key (disimpan di HP ini)")
            Field(pv.apiKey, "API key", { edit(provider.copy(apiKey = it.trim())) }, secret = true)
            Number("Context window", pv.contextWindow) { edit(provider.copy(contextWindow = it)) }
            Number("Maks. token jawaban", pv.maxTokens) { edit(provider.copy(maxTokens = it)) }
            Number("Jumlah pesan terakhir dikirim", pv.lastN) { edit(provider.copy(lastN = it)) }
        }
        Chip("Hubungkan", true, !AiClient.connecting) {
            endInput()
            models = emptyList()
            message = "Menghubungi ${pv.name}…"
            AiClient.models(provider) { found, result ->
                if (provider.name == pv.name) {
                    models = found
                    message = result
                    data = store.load()
                }
            }
        }
        if (models.isNotEmpty()) {
            Note("Ketuk untuk memilih model")
            models.take(60).forEach { m -> Chip(m, m == pv.model) { edit(provider.copy(model = m)) } }
        }
        Head("Tambah penyedia custom")
        Field(newName, "Nama", { newName = it })
        Field(newUrl, "Base URL", { newUrl = it })
        Chip("Tambah") {
            val n = newName.trim()
            val url = newUrl.trim()
            message = when {
                n.isEmpty() || url.isEmpty() -> "Isi nama dan Base URL"
                AiCore.nameTaken(data.providers.map { it.name }, n) -> "Nama sudah ada"
                else -> {
                    endInput()
                    commit(providers = data.providers + Provider(n, url), pv = n)
                    newName = ""
                    newUrl = ""
                    "Penyedia $n ditambahkan"
                }
            }
        }
    }

    // ---------- Roleplay ----------

    @Composable
    private fun Roleplays() = Screen {
        val r = roleplay
        Chips {
            data.roleplays.forEach { x ->
                Chip(x.name, x.name == r.name) { endInput(); commit(rp = x.name) }
            }
        }
        Field(newRoleplay, "Nama roleplay baru", { newRoleplay = it })
        Chips {
            Chip("Tambah", true) {
                val n = newRoleplay.trim()
                message = when {
                    n.isEmpty() -> "Isi nama"
                    AiCore.nameTaken(data.roleplays.map { it.name }, n) -> "Nama sudah ada"
                    else -> {
                        endInput()
                        commit(roleplays = data.roleplays + Roleplay(n), rp = n)
                        newRoleplay = ""
                        ""
                    }
                }
            }
            Chip("Hapus ${r.name}", enabled = data.roleplays.size > 1) {
                confirm = "Hapus roleplay \"${r.name}\" beserta chatnya?" to {
                    val left = data.roleplays.filter { it.name != r.name }
                    commit(roleplays = left, rp = left.first().name)
                }
            }
        }
        key(r.name) {
            Head(r.name)
            Field(r.role, "Role (tokoh AI)", { edit(roleplay.copy(role = it)) })
            Field(r.system, "System prompt", { edit(roleplay.copy(system = it)) }, lines = 3)
            Field(r.docs, "Dokumen RAG (satu per baris)", { edit(roleplay.copy(docs = it)) }, lines = 3)
            Chip(if (r.ragOn) "RAG: Aktif" else "RAG: Mati", r.ragOn) { edit(roleplay.copy(ragOn = !roleplay.ragOn)) }
            Note("Memori")
            Field(r.memory, "Memori", { edit(roleplay.copy(memory = it)) }, lines = 3)
        }
    }

    // ---------- Chat ----------

    @Composable
    private fun Bubble(m: ChatMessage) {
        Text(
            (if (m.fromUser) "Kamu: " else "AI: ") + m.text,
            fontSize = 12.sp,
            color = Color(if (m.fromUser) p.opFg else p.digitFg),
            modifier = Modifier.fillMaxWidth()
                .background(Color(if (m.fromUser) p.opBg else p.digitBg), RoundedCornerShape(8.dp))
                .padding(6.dp)
        )
    }

    @Composable
    private fun Chat() {
        val r = roleplay
        val scroll = rememberScrollState()
        LaunchedEffect(r.name, r.messages.size, scroll.maxValue) { scroll.scrollTo(scroll.maxValue) }
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val user = r.messages.count { it.fromUser }
            Note("${r.name} · user $user · AI ${r.messages.size - user} · total ${r.messages.size}")
            Column(Modifier.weight(1f).verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                r.messages.forEach { Bubble(it) }
            }
            if (AiClient.busy == r.name) Note("Menunggu balasan…")
            Field(draft, "Tulis pesan…", { updateDraft(it) })
            Chips {
                Chip("Kirim", true, draft.isNotBlank() && AiClient.busy == null) {
                    endInput()
                    message = AiClient.send(store, data, provider, roleplay, draft) ?: run {
                        updateDraft("")
                        ""
                    }
                    data = store.load()
                }
                if (AiClient.busy != null) Chip("Batal") { AiClient.cancel() }
                Chip("Hapus chat", enabled = r.messages.isNotEmpty() && AiClient.busy != r.name) {
                    confirm = "Hapus chat \"${r.name}\"?" to { edit(roleplay.copy(messages = emptyList())) }
                }
            }
        }
    }

    // ---------- Context ----------

    @Composable
    private fun ContextView() = Screen {
        val pv = provider
        val c = AiCore.build(roleplay, pv, draft)
        Head("±${c.tokens} / ${c.budget} token")
        LinearProgressIndicator(
            progress = { if (c.budget == 0) 1f else (c.tokens.toFloat() / c.budget).coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth()
        )
        Note("Dikirim ${c.messages.size} pesan · dibuang ${c.dropped} · window ${pv.contextWindow} − jawaban ${pv.maxTokens}")
        if (c.tokens > c.budget) Note("⚠ Isi melebihi batas walau pesan lama sudah dibuang.")
        Head("Role system")
        Note(c.system.ifEmpty { "(kosong)" })
        Head("Memori")
        Note(c.memory.ifEmpty { "(kosong)" })
        Head("Hasil RAG")
        Note(c.rag.joinToString("\n").ifEmpty { "(tidak ada)" })
        Head("Pesan")
        c.messages.forEach { Bubble(it) }
    }
}
