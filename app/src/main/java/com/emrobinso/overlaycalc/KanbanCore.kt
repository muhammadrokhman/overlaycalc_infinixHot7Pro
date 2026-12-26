package com.emrobinso.overlaycalc

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.temporal.TemporalAdjusters

/** Logika Kanban murni (tanpa API Android) supaya bisa diuji di JVM. */

enum class Status(val label: String) { IDE("Ide"), AKAN("Akan"), DIKERJAKAN("Dikerjakan"), SELESAI("Selesai") }

enum class Repeat(val label: String) { NONE("Tidak"), HARIAN("Harian"), MINGGUAN("Mingguan"), BULANAN("Bulanan") }

enum class Urgency { LEWAT, HARI_INI, SEGERA, NETRAL }

data class Subtask(val text: String, val done: Boolean = false)

data class Task(
    val id: Long,
    val title: String,
    val status: Status = Status.AKAN,
    val important: Boolean = false,
    val dueDate: LocalDate? = null,
    val dueTime: LocalTime? = null,
    val label: String? = null,
    val subtasks: List<Subtask> = emptyList(),
    val focusDate: LocalDate? = null,
    val repeat: Repeat = Repeat.NONE,
    val spawned: Boolean = false,
    val createdAt: LocalDateTime,
    val movedAt: LocalDateTime = createdAt,
    val doneAt: LocalDateTime? = null,
    val deletedAt: LocalDateTime? = null
)

enum class HistoryRange(val label: String) { SEMUA("Semua"), MINGGU("Minggu ini"), BULAN("Bulan ini") }

object Kanban {
    const val MAX_DOING = 3
    const val MAX_FOCUS = 3
    const val STALE_DAYS = 5L

    fun urgency(t: Task, now: LocalDateTime): Urgency {
        val d = t.dueDate ?: return Urgency.NETRAL
        if (t.status == Status.SELESAI) return Urgency.NETRAL
        val today = now.toLocalDate()
        return when {
            d < today -> Urgency.LEWAT
            d == today -> if (t.dueTime != null && t.dueTime < now.toLocalTime()) Urgency.LEWAT else Urgency.HARI_INI
            d <= today.plusDays(3) -> Urgency.SEGERA
            else -> Urgency.NETRAL
        }
    }

    /** Urgensi, penting, tanggal+jam, waktu dibuat. */
    fun sort(tasks: List<Task>, now: LocalDateTime): List<Task> = tasks.sortedWith(
        compareBy<Task> { urgency(it, now).ordinal }
            .thenBy { if (it.important) 0 else 1 }
            .thenBy { it.dueDate ?: LocalDate.MAX }
            .thenBy { it.dueTime ?: LocalTime.MAX }
            .thenBy { it.createdAt }
    )

    fun active(tasks: List<Task>): List<Task> = tasks.filter { it.deletedAt == null }

    fun doingCount(tasks: List<Task>, exceptId: Long = -1): Int =
        active(tasks).count { it.status == Status.DIKERJAKAN && it.id != exceptId }

    fun canEnter(tasks: List<Task>, id: Long, to: Status): Boolean =
        to != Status.DIKERJAKAN || doingCount(tasks, id) < MAX_DOING

    fun nextId(tasks: List<Task>): Long = (tasks.maxOfOrNull { it.id } ?: 0L) + 1

    /**
     * Pindahkan status. Mengembalikan null bila ditolak (DIKERJAKAN penuh).
     * Semua cara pindah (tombol, drag, editor, centang) harus lewat sini.
     */
    fun move(tasks: List<Task>, id: Long, to: Status, now: LocalDateTime): List<Task>? {
        val t = tasks.firstOrNull { it.id == id } ?: return tasks
        if (t.status == to) return tasks
        if (!canEnter(tasks, id, to)) return null
        var moved = t.copy(status = to, movedAt = now, doneAt = null)
        var copy: Task? = null
        if (to == Status.SELESAI) {
            moved = moved.copy(doneAt = now, focusDate = null)
            if (t.repeat != Repeat.NONE && !t.spawned) {
                moved = moved.copy(spawned = true)
                copy = nextCopy(t, nextId(tasks), now)
            }
        }
        val out = tasks.map { if (it.id == id) moved else it }
        return if (copy == null) out else out + copy
    }

    fun nextDate(from: LocalDate, repeat: Repeat, today: LocalDate): LocalDate {
        var n = 0L
        var d: LocalDate
        do {
            n++
            d = when (repeat) {
                Repeat.MINGGUAN -> from.plusWeeks(n)
                Repeat.BULANAN -> from.plusMonths(n) // plusMonths membatasi ke akhir bulan
                else -> from.plusDays(n)
            }
        } while (d <= today)
        return d
    }

    private fun nextCopy(t: Task, id: Long, now: LocalDateTime): Task {
        val today = now.toLocalDate()
        return t.copy(
            id = id,
            status = Status.AKAN,
            subtasks = t.subtasks.map { it.copy(done = false) },
            dueDate = nextDate(t.dueDate ?: today, t.repeat, today),
            focusDate = null,
            spawned = false,
            createdAt = now,
            movedAt = now,
            doneAt = null,
            deletedAt = null
        )
    }

    /** Simpan hasil editor; perubahan status tetap tunduk pada aturan pindah. */
    fun update(tasks: List<Task>, edited: Task, now: LocalDateTime): List<Task>? {
        val old = tasks.firstOrNull { it.id == edited.id } ?: return tasks
        val fields = edited.copy(
            status = old.status, movedAt = old.movedAt, doneAt = old.doneAt,
            spawned = old.spawned, focusDate = old.focusDate
        )
        return move(tasks.map { if (it.id == edited.id) fields else it }, edited.id, edited.status, now)
    }

    fun isStale(t: Task, now: LocalDateTime): Boolean =
        (t.status == Status.AKAN || t.status == Status.DIKERJAKAN) &&
            !t.movedAt.isAfter(now.minusDays(STALE_DAYS))

    // ---------- fokus ----------

    fun focused(tasks: List<Task>, today: LocalDate): List<Task> =
        active(tasks).filter { it.focusDate == today && it.status != Status.SELESAI }

    /** null bila sudah 3 fokus hari ini. */
    fun toggleFocus(tasks: List<Task>, id: Long, today: LocalDate): List<Task>? {
        val t = tasks.firstOrNull { it.id == id } ?: return tasks
        val on = t.focusDate == today
        if (!on && focused(tasks, today).size >= MAX_FOCUS) return null
        return tasks.map { if (it.id == id) it.copy(focusDate = if (on) null else today) else it }
    }

    /** Fokus dari hari terakhir sebelum hari ini, untuk ditawarkan dilanjutkan. */
    fun previousFocus(tasks: List<Task>, today: LocalDate): List<Task> {
        if (focused(tasks, today).isNotEmpty()) return emptyList()
        val old = active(tasks).filter {
            it.status != Status.SELESAI && it.focusDate != null && it.focusDate < today
        }
        val last = old.maxOfOrNull { it.focusDate!! } ?: return emptyList()
        return old.filter { it.focusDate == last }.take(MAX_FOCUS)
    }

    // ---------- review, riwayat, sampah ----------

    fun doneSince(tasks: List<Task>, today: LocalDate, days: Long = 7): List<Task> =
        active(tasks).filter { it.doneAt != null && it.doneAt.toLocalDate() > today.minusDays(days) }
            .sortedByDescending { it.doneAt }

    fun overdue(tasks: List<Task>, now: LocalDateTime): List<Task> =
        active(tasks).filter { urgency(it, now) == Urgency.LEWAT }

    fun stale(tasks: List<Task>, now: LocalDateTime): List<Task> = active(tasks).filter { isStale(it, now) }

    fun history(tasks: List<Task>, range: HistoryRange, label: String?, today: LocalDate): Map<LocalDate, List<Task>> {
        val from = when (range) {
            HistoryRange.SEMUA -> LocalDate.MIN
            HistoryRange.MINGGU -> today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
            HistoryRange.BULAN -> today.withDayOfMonth(1)
        }
        return active(tasks)
            .filter { it.doneAt != null && it.doneAt.toLocalDate() >= from && (label == null || it.label == label) }
            .sortedByDescending { it.doneAt }
            .groupBy { it.doneAt!!.toLocalDate() }
    }

    fun purge(tasks: List<Task>, now: LocalDateTime): List<Task> =
        tasks.filterNot { it.deletedAt != null && !it.deletedAt.isAfter(now.minusYears(1)) }

    fun restore(tasks: List<Task>, id: Long, now: LocalDateTime): List<Task> = tasks.map {
        if (it.id != id) {
            it
        } else if (!canEnter(tasks, id, it.status)) {
            it.copy(deletedAt = null, status = Status.AKAN, movedAt = now)
        } else {
            it.copy(deletedAt = null)
        }
    }
}
