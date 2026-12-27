package com.emrobinso.overlaycalc

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.EditText
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/** Tab Kanban. */
class KanbanPanel(ctx: Context, p: Palette, focusable: (Boolean) -> Unit) : ComposePanel(ctx, p, focusable) {

    private val store = KanbanStore(ctx)
    private val sp = Prefs.sp(ctx)
    private val dateFmt = DateTimeFormatter.ofPattern("dd/MM/yyyy")

    private var tasks by mutableStateOf(emptyList<Task>())
    private var shortcuts by mutableStateOf(emptyList<Shortcut>())
    private var now by mutableStateOf(LocalDateTime.now())
    private var tab by mutableStateOf(sp.getInt("kb_tab", 0).coerceIn(0, 5))
    private var message by mutableStateOf("")
    private var editing by mutableStateOf<Task?>(null)
    private var confirm by mutableStateOf<Pair<String, () -> Unit>?>(null)

    // To-do
    private var draft by mutableStateOf(sp.getString("kb_draft", "") ?: "")
    private var asIdea by mutableStateOf(false)
    private var panelOpen by mutableStateOf(false)
    private var dismissedFocus by mutableStateOf(sp.getString("kb_dismiss", ""))
    private var inputRef: EditText? = null

    // Papan
    private var fit by mutableStateOf(sp.getBoolean("kb_fit", true))
    private var zoom by mutableStateOf(sp.getFloat("kb_zoom", 1f))
    private var dragId by mutableStateOf<Long?>(null)
    private var dragAt by mutableStateOf(Offset.Zero)
    private var boardOrigin = Offset.Zero
    private val columns = HashMap<Status, Rect>()

    // Riwayat
    private var range by mutableStateOf(HistoryRange.SEMUA)
    private var labelFilter by mutableStateOf<String?>(null)

    // Shortcut
    private var scName by mutableStateOf("")
    private var scContent by mutableStateOf("")
    private var scEditing by mutableStateOf<String?>(null)
    private var importText by mutableStateOf("")

    init {
        tasks = store.tasks()
        shortcuts = store.shortcuts()
        commit(Kanban.purge(tasks, now))
    }

    override fun handleBack(): Boolean {
        if (confirm != null) { confirm = null; return true }
        if (editing != null) { closeEditor(); return true }
        if (tab != 0) { select(0); return true }
        return false
    }

    override fun dispose() {
        super.dispose()
        store.close()
    }

    private fun commit(new: List<Task>) {
        try {
            store.saveTasks(tasks, new)
            tasks = new
        } catch (e: Exception) {
            message = "Gagal menyimpan: ${e.message}"
        }
    }

    private fun refresh() {
        now = LocalDateTime.now()
    }

    private fun select(i: Int) {
        endInput()
        refresh()
        message = ""
        tab = i
        sp.edit().putInt("kb_tab", i).apply()
    }

    private fun move(id: Long, to: Status) {
        refresh()
        val result = Kanban.move(tasks, id, to, now)
        if (result == null) message = "Dikerjakan maksimal ${Kanban.MAX_DOING} tugas"
        else { message = ""; commit(result) }
    }

    private fun change(id: Long, f: (Task) -> Task) = commit(tasks.map { if (it.id == id) f(it) else it })

    // ---------- kerangka ----------

    @Composable
    override fun Body() {
        LaunchedEffect(Unit) {
            while (true) {
                delay(30_000)
                refresh()
            }
        }
        val names = listOf("To-do" to "✅", "Papan" to "📊", "Review" to "🔍", "Riwayat" to "📅", "Sampah" to "🗑", "Shortcut" to "⚡")
        Box(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                if (message.isNotEmpty()) Note(message)
                Box(Modifier.weight(1f).fillMaxWidth().padding(4.dp)) {
                    when (tab) {
                        0 -> Todo()
                        1 -> Board()
                        2 -> Review()
                        3 -> History()
                        4 -> Trash()
                        else -> Shortcuts()
                    }
                }
                SubTabs(names)
            }
            editing?.let { Editor(it) }
            confirm?.let { (text, yes) -> Confirm(text, { confirm = null }) { confirm = null; yes() } }
        }
    }

    /** Sub-tab di bawah, lebar dibagi rata supaya pas di layar. */
    @Composable
    private fun SubTabs(names: List<Pair<String, String>>) {
        Row(Modifier.fillMaxWidth().background(Color(p.barBg), RoundedCornerShape(10.dp)).padding(2.dp)) {
            names.forEachIndexed { i, (name, icon) ->
                val fg = Color(if (tab == i) p.opFg else p.barFg)
                Column(
                    Modifier.weight(1f)
                        .background(if (tab == i) Color(p.opBg) else Color.Transparent, RoundedCornerShape(8.dp))
                        .clickable { select(i) }
                        .padding(vertical = 2.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(icon, fontSize = 11.sp, lineHeight = 13.sp, color = fg)
                    Text(name, fontSize = 8.sp, lineHeight = 10.sp, color = fg, maxLines = 1, softWrap = false)
                }
            }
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

    // ---------- kartu ----------

    private fun colors(t: Task): Pair<Color, Color> = when (Kanban.urgency(t, now)) {
        Urgency.LEWAT -> Color(0xFF8E1B1B) to Color.White
        Urgency.HARI_INI -> Color(0xFF9A4A00) to Color.White
        Urgency.SEGERA -> Color(0xFFF2CF4A) to Color.Black
        Urgency.NETRAL -> Color(p.digitBg) to Color(p.digitFg)
    }

    private fun info(t: Task): String = listOfNotNull(
        t.dueDate?.format(dateFmt),
        t.dueTime?.toString(),
        t.label?.let { "#$it" },
        if (t.subtasks.isEmpty()) null else "${t.subtasks.count { it.done }}/${t.subtasks.size}",
        if (t.repeat == Repeat.NONE) null else "🔁 ${t.repeat.label}",
        if (Kanban.isStale(t, now)) "mandek" else null
    ).joinToString(" · ")

    @Composable
    private fun Card(t: Task, star: Boolean, modifier: Modifier = Modifier, extra: @Composable () -> Unit = {}) {
        val (bg, fg) = colors(t)
        val done = t.status == Status.SELESAI
        Column(
            modifier.fillMaxWidth().background(bg, RoundedCornerShape(8.dp)).clickable { editing = t }.padding(6.dp)
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (done) "☑" else "☐", color = fg, fontSize = 18.sp,
                    modifier = Modifier.clickable { move(t.id, if (done) Status.AKAN else Status.SELESAI) })
                Column(Modifier.weight(1f)) {
                    Text((if (t.important) "❗ " else "") + t.title, color = fg, fontSize = 13.sp,
                        maxLines = 3, overflow = TextOverflow.Ellipsis)
                    val i = info(t)
                    if (i.isNotEmpty()) Text(i, color = fg, fontSize = 10.sp)
                }
                Text("⧉", color = fg, fontSize = 18.sp,
                    modifier = Modifier.clickable { copyTask(t) }.padding(horizontal = 2.dp))
                if (star && !done) {
                    Text(if (t.focusDate == now.toLocalDate()) "★" else "☆", color = fg, fontSize = 18.sp,
                        modifier = Modifier.clickable {
                            val r = Kanban.toggleFocus(tasks, t.id, now.toLocalDate())
                            if (r == null) message = "Fokus maksimal ${Kanban.MAX_FOCUS}" else commit(r)
                        })
                }
            }
            extra()
        }
    }

    /** Hanya judul tugas: tanpa urgensi, label, maupun waktu. */
    private fun copyTask(t: Task) {
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("tugas", t.title))
        message = "Tugas disalin"
    }

    // ---------- To-do ----------

    private fun updateDraft(v: String) {
        draft = v
        sp.edit().putString("kb_draft", v).apply()
    }

    private fun insert(token: String) {
        val e = inputRef
        val at = e?.selectionStart?.coerceIn(0, draft.length) ?: draft.length
        val before = draft.substring(0, at)
        val add = (if (before.isEmpty() || before.last().isWhitespace()) "" else " ") + token + " "
        updateDraft(before + add + draft.substring(at))
        e?.post { e.setSelection((at + add.length).coerceAtMost(e.text.length)) }
    }

    private fun addTasks() {
        refresh()
        val parsed = KanbanParser.parse(draft, now, shortcuts)
        if (parsed.isEmpty()) {
            message = "Tidak ada judul tugas"
            return
        }
        var id = Kanban.nextId(tasks)
        commit(tasks + parsed.map {
            Task(id++, it.title, if (asIdea) Status.IDE else Status.AKAN, it.important, it.dueDate, it.dueTime,
                it.label, createdAt = now)
        })
        message = "${parsed.size} tugas ditambahkan"
        updateDraft("")
    }

    @Composable
    private fun Todo() = Screen {
        val today = now.toLocalDate()
        ActionField(draft, "Tugas baru… (satu per baris atau ;)", { updateDraft(it) }, lines = 2,
            ref = { inputRef = it }, onEmptyClipboard = { message = "Clipboard kosong" })
        Chips {
            Chip("Tambah", true) { addTasks() }
            Chip(if (asIdea) "Masuk: Ide" else "Masuk: Akan") { asIdea = !asIdea }
            Chip(if (panelOpen) "Shortcut ▲" else "Shortcut ▼") { panelOpen = !panelOpen }
        }
        if (panelOpen) Chips {
            listOf("hari ini", "besok", "lusa", "jumat", "minggu depan", "jam 9", "!", "#").forEach { s ->
                Chip(s) { insert(s) }
            }
            shortcuts.forEach { s -> Chip("/${s.name}") { insert("/${s.name}") } }
        }
        val previous = Kanban.previousFocus(tasks, today)
        if (previous.isNotEmpty() && dismissedFocus != today.toString()) {
            Head("Lanjutkan fokus sebelumnya?")
            previous.forEach { Note("• ${it.title}") }
            Chips {
                Chip("Lanjutkan", true) {
                    val ids = previous.map { it.id }.toSet()
                    commit(tasks.map { if (it.id in ids) it.copy(focusDate = today) else it })
                }
                Chip("Tidak") {
                    dismissedFocus = today.toString()
                    sp.edit().putString("kb_dismiss", today.toString()).apply()
                }
            }
        }
        val active = Kanban.active(tasks)
        val focus = Kanban.focused(tasks, today)
        val open = active.filter { it.status != Status.SELESAI && it !in focus }
        val due = open.filter { Kanban.urgency(it, now) != Urgency.NETRAL }
        val rest = open - due.toSet()
        Section("Fokus Hari Ini (${focus.size}/${Kanban.MAX_FOCUS})", focus)
        Section("Jatuh Tempo", due)
        Section("Lainnya", rest.filter { it.status != Status.IDE })
        Section("Ide", rest.filter { it.status == Status.IDE })
        Section("Selesai Hari Ini", active.filter { it.doneAt?.toLocalDate() == today })
    }

    @Composable
    private fun Section(title: String, list: List<Task>) {
        if (list.isEmpty()) return
        Head(title)
        Kanban.sort(list, now).forEach { t -> key(t.id) { Card(t, star = true) } }
    }

    // ---------- Papan ----------

    private fun applyZoom(z: Float) {
        zoom = z.coerceIn(0.6f, 1.6f)
        sp.edit().putFloat("kb_zoom", zoom).apply()
    }

    @Composable
    private fun Board() {
        Column(Modifier.fillMaxSize().onGloballyPositioned { boardOrigin = it.positionInRoot() }) {
            Chips {
                Chip(if (fit) "Pas layar" else "Detail", true) {
                    fit = !fit
                    columns.clear()
                    sp.edit().putBoolean("kb_fit", fit).apply()
                }
                Chip("−") { applyZoom(zoom - 0.1f) }
                Chip("${(zoom * 100).toInt()}%") { applyZoom(1f) }
                Chip("+") { applyZoom(zoom + 0.1f) }
            }
            Box(
                Modifier.weight(1f).fillMaxWidth().pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        do {
                            val e = awaitPointerEvent(PointerEventPass.Initial)
                            if (e.changes.count { it.pressed } >= 2) {
                                val z = e.calculateZoom()
                                if (z != 1f) applyZoom(zoom * z)
                                e.changes.forEach { it.consume() }
                            }
                        } while (e.changes.any { it.pressed })
                    }
                }
            ) {
                val base = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(base.density * zoom, base.fontScale)) {
                    if (fit) {
                        Column(Modifier.fillMaxSize()) {
                            Status.values().toList().chunked(2).forEach { pair ->
                                Row(Modifier.weight(1f)) {
                                    pair.forEach { Lane(it, Modifier.weight(1f).fillMaxHeight()) }
                                }
                            }
                        }
                    } else {
                        Row(Modifier.fillMaxSize().horizontalScroll(rememberScrollState())) {
                            Status.values().forEach { Lane(it, Modifier.width(200.dp).fillMaxHeight()) }
                        }
                    }
                }
            }
        }
        val dragged = tasks.firstOrNull { it.id == dragId }
        if (dragged != null) {
            Text(
                dragged.title, fontSize = 12.sp, color = Color(p.opFg), maxLines = 1,
                modifier = Modifier
                    .offset { IntOffset((dragAt.x - boardOrigin.x).toInt(), (dragAt.y - boardOrigin.y).toInt()) }
                    .background(Color(p.opBg), RoundedCornerShape(8.dp))
                    .padding(8.dp)
            )
        }
    }

    @Composable
    private fun Lane(status: Status, modifier: Modifier) {
        val today = now.toLocalDate()
        var list = Kanban.active(tasks).filter { it.status == status }
        list = if (status == Status.SELESAI) {
            Kanban.doneSince(list, today)
        } else {
            Kanban.sort(list, now)
        }
        Column(
            modifier.padding(2.dp).background(Color(p.barBg), RoundedCornerShape(8.dp))
                .onGloballyPositioned { columns[status] = it.boundsInRoot() }.padding(3.dp)
        ) {
            val count = if (status == Status.DIKERJAKAN) "${list.size}/${Kanban.MAX_DOING}" else "${list.size}"
            Text("${status.label} ($count)", fontSize = 12.sp, color = Color(p.barFg))
            LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                items(list, key = { it.id }) { t -> BoardCard(t) }
            }
        }
    }

    @Composable
    private fun BoardCard(t: Task) {
        var origin by remember { mutableStateOf(Offset.Zero) }
        val drop by rememberUpdatedState({
            val id = dragId
            val target = columns.entries.firstOrNull { it.value.contains(dragAt) }?.key
            dragId = null
            if (id != null && target != null) move(id, target)
        })
        val drag = Modifier
            .onGloballyPositioned { origin = it.positionInRoot() }
            .pointerInput(t.id) {
                detectDragGesturesAfterLongPress(
                    onDragStart = { dragAt = origin + it; dragId = t.id },
                    onDrag = { change, amount -> change.consume(); dragAt += amount },
                    onDragEnd = { drop() },
                    onDragCancel = { dragId = null }
                )
            }
        Card(t, star = false, modifier = drag) {
            val i = t.status.ordinal
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Chip("◀", enabled = i > 0) { move(t.id, Status.values()[i - 1]) }
                Chip("▶", enabled = i < 3) { move(t.id, Status.values()[i + 1]) }
            }
        }
    }

    // ---------- Review, Riwayat, Sampah ----------

    @Composable
    private fun Review() = Screen {
        val done = Kanban.doneSince(tasks, now.toLocalDate())
        val late = Kanban.overdue(tasks, now)
        val stale = Kanban.stale(tasks, now)
        Head("Selesai 7 hari: ${done.size} · Terlambat: ${late.size} · Mandek: ${stale.size}")
        val decide = Kanban.sort((late + stale).distinct(), now)
        Head("Perlu diputuskan")
        if (decide.isEmpty()) Note("Tidak ada.")
        decide.forEach { t -> key(t.id) { Card(t, star = false) } }
        Head("Selesai 7 hari terakhir")
        if (done.isEmpty()) Note("Belum ada.")
        done.forEach { t -> key(t.id) { Card(t, star = false) } }
    }

    @Composable
    private fun History() {
        val labels = Kanban.active(tasks).filter { it.doneAt != null }.mapNotNull { it.label }.distinct().sorted()
        val groups = Kanban.history(tasks, range, labelFilter, now.toLocalDate()).toList()
        Column(Modifier.fillMaxSize()) {
            Chips { HistoryRange.values().forEach { r -> Chip(r.label, range == r) { range = r } } }
            if (labels.isNotEmpty() || labelFilter != null) Chips {
                Chip("Semua label", labelFilter == null) { labelFilter = null }
                labels.forEach { l -> Chip("#$l", labelFilter == l) { labelFilter = l } }
            }
            if (groups.isEmpty()) Note("Belum ada tugas selesai.")
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                groups.forEach { (date: LocalDate, list) ->
                    item(key = date.toString()) { Head(date.format(dateFmt)) }
                    items(list, key = { it.id }) { t -> Card(t, star = false) }
                }
            }
        }
    }

    @Composable
    private fun Trash() = Screen {
        val list = tasks.filter { it.deletedAt != null }.sortedByDescending { it.deletedAt }
        Note("Terhapus otomatis setelah 1 tahun.")
        if (list.isEmpty()) Note("Sampah kosong.")
        list.forEach { t ->
            key(t.id) {
                Head(t.title)
                Chips {
                    Chip("Pulihkan", true) { refresh(); commit(Kanban.restore(tasks, t.id, now)) }
                    Chip("⧉ Salin") { copyTask(t) }
                    Chip("Hapus permanen") {
                        confirm = "Hapus permanen \"${t.title}\"?" to { commit(tasks.filter { it.id != t.id }) }
                    }
                }
            }
        }
    }

    // ---------- Shortcut ----------

    private fun copy(text: String) {
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("prompt", text))
        message = "Disalin"
    }

    private fun resetForm() {
        scName = ""
        scContent = ""
        scEditing = null
    }

    private fun saveShortcut() {
        val name = scName.trim().removePrefix("/")
        val content = scContent.trim()
        message = when {
            !KanbanParser.validName(name) -> "Nama hanya a-z 0-9 _ - (maks 30)"
            content.isEmpty() -> "Isi kosong"
            name != scEditing && shortcuts.any { it.name == name } -> "Nama /$name sudah ada"
            else -> {
                scEditing?.let { if (it != name) store.deleteShortcut(it) }
                store.putShortcut(Shortcut(name, content))
                shortcuts = store.shortcuts()
                resetForm()
                "Shortcut disimpan"
            }
        }
    }

    @Composable
    private fun Shortcuts() = Screen {
        Note(
            "Sintaks: hari ini, besok, lusa, minggu depan, N hari lagi, senin..sabtu, ahad, hari minggu, dd/mm, " +
                "jam 9 / 14.30, ! atau !penting, #label. Pisahkan tugas dengan baris baru atau ;. Pakai /nama untuk shortcut."
        )
        Head(if (scEditing == null) "Buat shortcut" else "Edit /$scEditing")
        val empty = { message = "Clipboard kosong" }
        ActionField(scName, "nama", { scName = it }, onEmptyClipboard = empty)
        ActionField(scContent, "isi", { scContent = it }, lines = 2, onEmptyClipboard = empty)
        Chips {
            Chip("Simpan", true) { saveShortcut() }
            Chip("Batal") { resetForm() }
            Chip("Salin prompt AI") { copy(KanbanParser.AI_PROMPT) }
        }
        shortcuts.forEach { s ->
            key(s.name) {
                Head("/${s.name} · ${if (KanbanParser.isFull(s.content, now)) "Penuh" else "Sebagian"}")
                Note(s.content)
                Chips {
                    Chip("Edit") { scEditing = s.name; scName = s.name; scContent = s.content }
                    Chip("Hapus") {
                        confirm = "Hapus /${s.name}?" to {
                            store.deleteShortcut(s.name)
                            shortcuts = store.shortcuts()
                        }
                    }
                }
            }
        }
        Head("Impor")
        ActionField(importText, "/nama = isi (satu per baris)", { importText = it }, lines = 3, onEmptyClipboard = empty)
        Chips {
            Chip("Impor", true) {
                val (ok, failed) = KanbanParser.import(importText, shortcuts)
                ok.forEach { store.putShortcut(it) }
                shortcuts = store.shortcuts()
                importText = failed.joinToString("\n")
                message = "${ok.size} diimpor, ${failed.size} gagal"
            }
        }
    }

    // ---------- editor ----------

    private fun closeEditor() {
        endInput()
        editing = null
        message = ""
    }

    @Composable
    private fun Editor(task: Task) {
        var title by remember(task.id) { mutableStateOf(task.title) }
        var status by remember(task.id) { mutableStateOf(task.status) }
        var important by remember(task.id) { mutableStateOf(task.important) }
        var date by remember(task.id) { mutableStateOf(task.dueDate?.format(dateFmt) ?: "") }
        var time by remember(task.id) { mutableStateOf(task.dueTime?.toString() ?: "") }
        var label by remember(task.id) { mutableStateOf(task.label ?: "") }
        var repeat by remember(task.id) { mutableStateOf(task.repeat) }
        var subs by remember(task.id) { mutableStateOf(task.subtasks) }
        var newSub by remember(task.id) { mutableStateOf("") }

        fun save() {
            val d = try {
                if (date.isBlank()) null else LocalDate.parse(date.trim(), DateTimeFormatter.ofPattern("d/M/yyyy"))
            } catch (e: Exception) {
                message = "Tanggal harus dd/mm/yyyy"
                return
            }
            var tm = try {
                if (time.isBlank()) null
                else LocalTime.parse(time.trim().replace('.', ':'), DateTimeFormatter.ofPattern("H:mm"))
            } catch (e: Exception) {
                message = "Jam harus hh:mm"
                return
            }
            if (title.isBlank()) {
                message = "Judul kosong"
                return
            }
            refresh()
            val allSubs = if (newSub.isBlank()) subs else subs + Subtask(newSub.trim())
            val edited = task.copy(
                title = title.trim(), status = status, important = important,
                dueDate = d ?: if (tm != null) now.toLocalDate() else null, dueTime = tm,
                label = label.trim().removePrefix("#").lowercase().ifEmpty { null },
                repeat = repeat, subtasks = allSubs.filter { it.text.isNotBlank() }
            )
            val result = Kanban.update(tasks, edited, now)
            if (result == null) message = "Dikerjakan maksimal ${Kanban.MAX_DOING} tugas"
            else { commit(result); closeEditor() }
        }

        Column(
            Modifier.fillMaxSize().background(Color(p.bg)).clickable { }.verticalScroll(rememberScrollState()).padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Chips {
                Chip("Simpan", true) { save() }
                Chip("Batal") { closeEditor() }
                Chip("Hapus ke Sampah") {
                    change(task.id) { it.copy(deletedAt = LocalDateTime.now(), focusDate = null) }
                    closeEditor()
                }
            }
            if (message.isNotEmpty()) Note(message)
            Field(title, "Judul", { title = it })
            Chips { Status.values().forEach { s -> Chip(s.label, status == s) { status = s } } }
            Chips { Chip(if (important) "❗ Penting" else "Tidak penting", important) { important = !important } }
            Field(date, "Tanggal dd/mm/yyyy", { date = it })
            Field(time, "Jam hh:mm", { time = it })
            Field(label, "Label", { label = it })
            Note("Ulangi")
            Chips { Repeat.values().forEach { r -> Chip(r.label, repeat == r) { repeat = r } } }
            Note("Subtugas")
            subs.forEachIndexed { i, s ->
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    Chip(if (s.done) "☑" else "☐", s.done) {
                        subs = subs.mapIndexed { j, x -> if (j == i) x.copy(done = !x.done) else x }
                    }
                    Field(s.text, "Subtugas", { v ->
                        subs = subs.mapIndexed { j, x -> if (j == i) x.copy(text = v) else x }
                    }, Modifier.weight(1f))
                    Chip("✕") { subs = subs.filterIndexed { j, _ -> j != i } }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Field(newSub, "Subtugas baru", { newSub = it }, Modifier.weight(1f))
                Chip("+") {
                    if (newSub.isNotBlank()) {
                        subs = subs + Subtask(newSub.trim())
                        newSub = ""
                    }
                }
            }
        }
    }
}
