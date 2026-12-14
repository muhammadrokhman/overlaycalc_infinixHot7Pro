package com.emrobinso.overlaycalc

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClaudeDataTest {

    private val json = """{"id_chat":"a-1","waktu":"2026-01-01T08:00:00+07:00","giliran":1,
        "perkiraan_token_jawaban":0,"perkiraan_token_chat":500,"saran":"lanjut"}"""

    private fun rec(waktu: String, giliran: Long = 1, id: String = "a") =
        ClaudeRecord(id, waktu, giliran, 10, 20, "lanjut")

    @Test
    fun parseIgnoresSurroundingText() {
        val r = ClaudeData.parse("Jawaban { bukan json }\n```json\n$json\n```\nselesai")
        assertNotNull(r)
        assertEquals("a-1", r!!.idChat)
        assertEquals(500L, r.tokenChat)
    }

    @Test
    fun parseRejectsBadFields() {
        val bad = listOf(
            json.replace("\"a-1\"", "\"\""),
            json.replace("+07:00", ""),
            json.replace("\"giliran\":1", "\"giliran\":0"),
            json.replace("\"giliran\":1", "\"giliran\":\"1\""),
            json.replace("\"giliran\":1", "\"giliran\":1.5"),
            json.replace("jawaban\":0", "jawaban\":-1"),
            json.replace("\"lanjut\"", "\"stop\""),
            json.replace("\"perkiraan_token_chat\":500,", ""),
            json.dropLast(1),
            "halo"
        )
        for (b in bad) assertNull(b, ClaudeData.parse(b))
    }

    @Test
    fun stateAndDuplicate() {
        val saved = listOf(ClaudeData.parse(json)!!)
        assertEquals(PasteState.EMPTY, ClaudeData.state(null, saved))
        assertEquals(PasteState.EMPTY, ClaudeData.state("  ", saved))
        assertEquals(PasteState.INVALID, ClaudeData.state("halo", saved))
        assertEquals(PasteState.DUPLICATE, ClaudeData.state(json, saved))
        assertEquals(PasteState.READY, ClaudeData.state(json.replace("\"giliran\":1", "\"giliran\":2"), saved))
    }

    @Test
    fun storePersistsAndRejectsDuplicate() {
        val file = File.createTempFile("claude", ".jsonl").also { it.delete() }
        val r = rec("2026-01-01T08:00:00+07:00", id = "x \"y\" \\ z")
        assertTrue(ClaudeStore(file).add(r))
        assertFalse(ClaudeStore(file).add(r.copy(tokenChat = 99)))
        assertEquals(listOf(r), ClaudeStore(file).load())
        file.delete()
    }

    @Test
    fun sessionChangesAfterFiveHours() {
        val s = ClaudeData.sessions(
            listOf(
                rec("2026-01-01T13:00:00+07:00", 3),
                rec("2026-01-01T08:00:00+07:00", 1),
                rec("2026-01-01T12:59:59+07:00", 2),
                rec("2026-01-01T19:00:00+07:00", 4)
            )
        )
        assertEquals(listOf(2, 1, 1), s.map { it.records.size })
        assertEquals(rec("2026-01-01T13:00:00+07:00").millis, s[1].start)
    }

    @Test
    fun pagination() {
        val all = (1L..45L).map { rec("2026-01-01T08:00:00+07:00", it) }
        val first = ClaudeData.page(all, 1)
        assertEquals(3, first.pageCount)
        assertEquals(20, first.records.size)
        assertEquals(45L, first.records.first().giliran)
        assertEquals(5, ClaudeData.page(all, 3).records.size)
        assertEquals(3, ClaudeData.page(all, 9).page)
        assertEquals(1, ClaudeData.page(emptyList(), 1).pageCount)
    }
}
