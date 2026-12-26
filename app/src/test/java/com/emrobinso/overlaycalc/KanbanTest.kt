package com.emrobinso.overlaycalc

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KanbanTest {
    // Minggu, 27 Des 2026 10:00
    private val now = LocalDateTime.of(2026, 12, 27, 10, 0)
    private val today = now.toLocalDate()

    private fun one(s: String, sc: List<Shortcut> = emptyList()) = KanbanParser.parse(s, now, sc).single()
    private fun task(id: Long, status: Status = Status.AKAN, due: LocalDate? = null, time: LocalTime? = null) =
        Task(id, "t$id", status, dueDate = due, dueTime = time, createdAt = now)

    @Test fun kataTanggal() {
        assertEquals(today, one("a hari ini").dueDate)
        assertEquals(today.plusDays(1), one("a besok").dueDate)
        assertEquals(today.plusDays(2), one("a lusa").dueDate)
        assertEquals(today.plusDays(7), one("a minggu depan").dueDate)
        assertEquals(today.plusDays(10), one("a 10 hari lagi").dueDate)
        assertEquals(today.plusDays(1), one("a senin").dueDate)
        assertEquals(today.plusDays(7), one("a ahad").dueDate)
        assertEquals(today.plusDays(7), one("a hari minggu").dueDate)
        assertNull(one("libur minggu").dueDate)
    }

    @Test fun tanggalAngka() {
        assertEquals(LocalDate.of(2026, 12, 31), one("a 31/12").dueDate)
        assertEquals(LocalDate.of(2027, 1, 5), one("a 05/01").dueDate)
        val bad = one("a 31/02")
        assertNull(bad.dueDate)
        assertEquals("a 31/02", bad.title)
    }

    @Test fun jamLabelPenting() {
        val p = one("#kerja rapat jam 14.30 ! tim #lain")
        assertEquals(LocalTime.of(14, 30), p.dueTime)
        assertEquals(today, p.dueDate)
        assertEquals("kerja", p.label)
        assertTrue(p.important)
        assertEquals("rapat tim #lain", p.title)
        assertEquals(LocalTime.of(9, 0), one("a jam 9").dueTime)
        assertEquals("a jam 25", one("a jam 25").title)
    }

    @Test fun hanyaTanggalPertama() {
        val p = one("a besok lusa")
        assertEquals(today.plusDays(1), p.dueDate)
        assertEquals("a lusa", p.title)
    }

    @Test fun barisBulletDanShortcut() {
        val sc = listOf(Shortcut("r", "rapat jam 9; lapor"), Shortcut("p", "! #kerja"))
        val list = KanbanParser.parse("- satu\n2. dua; /r\ntiga /p /x", now, sc)
        assertEquals(listOf("satu", "dua", "rapat", "lapor", "tiga /x"), list.map { it.title })
        assertTrue(list.last().important)
        assertEquals("kerja", list.last().label)
    }

    @Test fun jenisDanImpor() {
        assertTrue(KanbanParser.isFull("rapat besok", now))
        assertTrue(!KanbanParser.isFull("besok ! #a", now))
        val (ok, gagal) = KanbanParser.import("/a = satu\n/A = x\nsalah\n/a = dobel\n/b=dua", emptyList())
        assertEquals(listOf("a", "b"), ok.map { it.name })
        assertEquals(listOf("/A = x", "salah", "/a = dobel"), gagal)
    }

    @Test fun urgensiDanUrutan() {
        assertEquals(Urgency.LEWAT, Kanban.urgency(task(1, due = today.minusDays(1)), now))
        assertEquals(Urgency.LEWAT, Kanban.urgency(task(1, due = today, time = LocalTime.of(9, 0)), now))
        assertEquals(Urgency.HARI_INI, Kanban.urgency(task(1, due = today), now))
        assertEquals(Urgency.SEGERA, Kanban.urgency(task(1, due = today.plusDays(3)), now))
        assertEquals(Urgency.NETRAL, Kanban.urgency(task(1, due = today.plusDays(4)), now))
        assertEquals(Urgency.NETRAL, Kanban.urgency(task(1, Status.SELESAI, today.minusDays(1)), now))
        val l = listOf(task(1), task(2, due = today), task(3).copy(important = true), task(4, due = today.minusDays(1)))
        assertEquals(listOf(4L, 2L, 3L, 1L), Kanban.sort(l, now).map { it.id })
    }

    @Test fun batasTiga() {
        val l = (1L..3L).map { task(it, Status.DIKERJAKAN) } + task(4)
        assertNull(Kanban.move(l, 4, Status.DIKERJAKAN, now))
        assertNull(Kanban.update(l, l[3].copy(status = Status.DIKERJAKAN), now))
        assertNotNull(Kanban.update(l, l[0].copy(title = "baru"), now))
        val deleted = l.map { if (it.id == 4L) it.copy(status = Status.DIKERJAKAN, deletedAt = now) else it }
        assertEquals(Status.AKAN, Kanban.restore(deleted, 4, now).last().status)
    }

    @Test fun berulangSatuSalinan() {
        val t = task(1, due = today.minusDays(10)).copy(repeat = Repeat.MINGGUAN, subtasks = listOf(Subtask("s", true)))
        val done = Kanban.move(listOf(t), 1, Status.SELESAI, now)!!
        assertEquals(2, done.size)
        assertEquals(Status.AKAN, done[1].status)
        assertTrue(done[1].dueDate!! > today)
        assertTrue(!done[1].subtasks[0].done)
        val undo = Kanban.move(done, 1, Status.AKAN, now)!!
        assertNull(undo[0].doneAt)
        assertEquals(2, Kanban.move(undo, 1, Status.SELESAI, now)!!.size)
    }

    @Test fun bulananAkhirBulan() {
        assertEquals(
            LocalDate.of(2027, 2, 28),
            Kanban.nextDate(LocalDate.of(2027, 1, 31), Repeat.BULANAN, LocalDate.of(2027, 1, 31))
        )
    }

    @Test fun fokusDanSampah() {
        var l = (1L..4L).map { task(it) }
        for (i in 1L..3L) l = Kanban.toggleFocus(l, i, today)!!
        assertNull(Kanban.toggleFocus(l, 4, today))
        assertEquals(3, Kanban.previousFocus(l, today.plusDays(1)).size)
        val old = task(9).copy(deletedAt = now.minusYears(1))
        assertEquals(4, Kanban.purge(l + old, now).size)
    }

    @Test fun konteksAi() {
        val p = Provider("x", contextWindow = 20, maxTokens = 10, lastN = 10)
        val r = Roleplay("a", messages = List(5) { ChatMessage(true, "12345678901234567890") })
        val c = AiCore.build(r, p, "baru")
        assertEquals("baru", c.messages.last().text)
        assertEquals(6, c.messages.size + c.dropped)
        assertTrue(c.tokens <= c.budget)
        assertEquals("Nama pengguna: Budi\nsuka kopi", AiCore.remember(AiCore.remember("", "nama saya Budi."), "ingat: suka kopi"))
    }
}
