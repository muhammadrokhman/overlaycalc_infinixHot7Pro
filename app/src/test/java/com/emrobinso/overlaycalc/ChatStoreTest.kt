package com.emrobinso.overlaycalc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ChatStoreTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val id = "0123456789abcdef0123456789abcdef"

    @Test
    fun pesanTersimpanUtuh() {
        val s = ChatStore(tmp.root)
        s.send("hp:a", "baris 1\nbaris\\n 2")
        assertEquals("baris 1\nbaris\\n 2", ChatStore(tmp.root).messages("hp:a").single().text)
        assertTrue(s.messages("hp:b").isEmpty())
        assertNull(s.send("hp:a", "   "))
    }

    @Test
    fun pesanMasukTidakGandaDanDihitungBelumDibaca() {
        val s = ChatStore(tmp.root)
        assertTrue(s.receive("web:x", id, "halo"))
        assertTrue(s.receive("web:x", id, "halo"))
        assertFalse(s.receive("web:x", "../x", "halo"))
        assertEquals(1, s.messages("web:x").size)
        assertEquals(1, s.unreadTotal())
        s.markRead("web:x")
        assertEquals(0, s.unreadTotal())
    }

    @Test
    fun terkirimDanHapus() {
        val s = ChatStore(tmp.root)
        val m = s.send("hp:a", "x")!!
        assertEquals(1, s.unsent("hp:a", 5).size)
        s.markSent("hp:a", listOf(m.id))
        assertTrue(s.unsent("hp:a", 5).isEmpty())
        s.delete("hp:a")
        assertTrue(s.messages("hp:a").isEmpty())
        assertTrue(s.convos().isEmpty())
    }

    @Test
    fun alamatTidakTertimpaKosong() {
        val s = ChatStore(tmp.root)
        s.touchConvo("hp:a", "HP\tA", "192.168.1.2", 48731)
        s.touchConvo("hp:a", "")
        val c = s.convo("hp:a")!!
        assertEquals("HP A", c.name)
        assertEquals("192.168.1.2", c.host)
        assertEquals(48731, c.port)
    }

    @Test
    fun buktiTerikatArahDanSesi() {
        val a = ChatStore.proof("hash", "c", "sesi1")
        assertNotEquals(a, ChatStore.proof("hash", "s", "sesi1"))
        assertNotEquals(a, ChatStore.proof("hash", "c", "sesi2"))
    }
}
