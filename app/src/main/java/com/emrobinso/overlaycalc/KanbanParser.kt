package com.emrobinso.overlaycalc

import java.time.DateTimeException
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.temporal.TemporalAdjusters

data class ParsedTask(
    val title: String,
    val dueDate: LocalDate?,
    val dueTime: LocalTime?,
    val important: Boolean,
    val label: String?
)

data class Shortcut(val name: String, val content: String)

/** Parser input cepat. Waktu memakai zona perangkat (pemanggil memberi LocalDateTime.now()). */
object KanbanParser {
    private val NAME = Regex("^[a-z0-9_-]{1,30}$")
    private val CALL = Regex("(?<![^\\s;])/([A-Za-z0-9_-]{1,30})(?![^\\s;])")
    private val BULLET = Regex("^\\s*(?:(?:[-*•]|\\d{1,3}[.)])(?:\\s+|$))?(?:\\[[ xX]?]\\s*)?")
    private val DDMM = Regex("^(\\d{1,2})/(\\d{1,2})$")
    private val CLOCK = Regex("^(\\d{1,2})(?:[.:](\\d{2}))?$")
    private val TAG = Regex("^#([\\p{L}\\p{N}_-]+)$")
    private val WEEKDAYS = mapOf(
        "senin" to DayOfWeek.MONDAY, "selasa" to DayOfWeek.TUESDAY, "rabu" to DayOfWeek.WEDNESDAY,
        "kamis" to DayOfWeek.THURSDAY, "jumat" to DayOfWeek.FRIDAY, "jum'at" to DayOfWeek.FRIDAY,
        "sabtu" to DayOfWeek.SATURDAY, "ahad" to DayOfWeek.SUNDAY
    )

    fun validName(name: String): Boolean = NAME.matches(name)

    /** /nama yang tidak dikenal dibiarkan apa adanya. Sekali jalan (tidak rekursif). */
    fun expand(text: String, shortcuts: List<Shortcut>): String {
        val map = shortcuts.associate { it.name to it.content }
        return CALL.replace(text) { map[it.groupValues[1].lowercase()] ?: it.value }
    }

    fun parse(input: String, now: LocalDateTime, shortcuts: List<Shortcut> = emptyList()): List<ParsedTask> =
        expand(input, shortcuts).split('\n', ';')
            .map { BULLET.replaceFirst(it, "").trim() }
            .filter { it.isNotEmpty() }
            .map { parseLine(it, now) }
            .filter { it.title.isNotEmpty() }

    private fun parseLine(line: String, now: LocalDateTime): ParsedTask {
        val today = now.toLocalDate()
        val words = line.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val keys = words.map { it.lowercase().trimEnd(',', '.') }
        val title = ArrayList<String>()
        var date: LocalDate? = null
        var time: LocalTime? = null
        var label: String? = null
        var important = false
        var i = 0
        while (i < words.size) {
            val k = keys[i]
            val next = keys.getOrNull(i + 1)
            var used = 0
            if (date == null) {
                var d: LocalDate? = null
                var n = 1
                when {
                    k == "hari" && next == "ini" -> { d = today; n = 2 }
                    k == "hari" && next == "minggu" -> { d = upcoming(today, DayOfWeek.SUNDAY); n = 2 }
                    k == "minggu" && next == "depan" -> { d = today.plusWeeks(1); n = 2 }
                    k == "besok" -> d = today.plusDays(1)
                    k == "lusa" -> d = today.plusDays(2)
                    k in WEEKDAYS -> d = upcoming(today, WEEKDAYS.getValue(k))
                    next == "hari" && keys.getOrNull(i + 2) == "lagi" -> {
                        val count = k.toIntOrNull()
                        if (count != null && count in 0..3650) { d = today.plusDays(count.toLong()); n = 3 }
                    }
                    else -> d = dayMonth(k, today)
                }
                if (d != null) { date = d; used = n }
            }
            if (used == 0 && time == null && k == "jam" && next != null) {
                val m = CLOCK.find(next)
                if (m != null) {
                    val h = m.groupValues[1].toInt()
                    val min = m.groupValues[2].ifEmpty { "0" }.toInt()
                    if (h in 0..23 && min in 0..59) { time = LocalTime.of(h, min); used = 2 }
                }
            }
            if (used == 0 && (k == "!" || k == "!penting" || k == "!tinggi")) {
                important = true
                used = 1
            }
            if (used == 0 && label == null) {
                val m = TAG.find(k)
                if (m != null) { label = m.groupValues[1]; used = 1 }
            }
            if (used == 0) { title.add(words[i]); used = 1 }
            i += used
        }
        if (time != null && date == null) date = today
        return ParsedTask(title.joinToString(" "), date, time, important, label)
    }

    private fun upcoming(today: LocalDate, day: DayOfWeek): LocalDate = today.with(TemporalAdjusters.next(day))

    private fun dayMonth(k: String, today: LocalDate): LocalDate? {
        val m = DDMM.find(k) ?: return null
        val day = m.groupValues[1].toInt()
        val month = m.groupValues[2].toInt()
        fun at(year: Int): LocalDate? = try {
            LocalDate.of(year, month, day)
        } catch (e: DateTimeException) {
            null
        }
        val here = at(today.year)
        return if (here != null && here >= today) here else at(today.year + 1)
    }

    /** true = shortcut Penuh (menghasilkan judul), false = Sebagian (hanya atribut). */
    fun isFull(content: String, now: LocalDateTime): Boolean = parse(content, now).isNotEmpty()

    /** Impor baris "/nama = isi". Baris gagal dikembalikan agar tetap di kotak. */
    fun import(text: String, existing: List<Shortcut>): Pair<List<Shortcut>, List<String>> {
        val added = ArrayList<Shortcut>()
        val failed = ArrayList<String>()
        val names = existing.mapTo(HashSet()) { it.name }
        for (line in text.split('\n')) {
            if (line.isBlank()) continue
            val eq = line.indexOf('=')
            val head = if (eq > 0) BULLET.replaceFirst(line.substring(0, eq), "").trim() else ""
            val name = head.removePrefix("/")
            val content = if (eq > 0) line.substring(eq + 1).trim() else ""
            if (head.startsWith("/") && validName(name) && content.isNotEmpty() && names.add(name)) {
                added.add(Shortcut(name, content))
            } else {
                failed.add(line)
            }
        }
        return added to failed
    }

    val AI_PROMPT = """
        Buatkan daftar shortcut untuk aplikasi tugas saya. Satu shortcut per baris dengan format persis:
        /nama = isi
        Aturan: nama unik, hanya a-z 0-9 _ -, maksimal 30 karakter. Isi boleh berupa tugas lengkap
        (pisahkan beberapa tugas dengan ";") atau hanya atribut. Atribut yang dikenali: hari ini, besok,
        lusa, minggu depan, N hari lagi, senin..sabtu, ahad, dd/mm, jam 9, jam 14.30, ! (penting), #label.
        Balas hanya baris shortcut, tanpa penjelasan. Kebutuhan saya:
    """.trimIndent()
}
