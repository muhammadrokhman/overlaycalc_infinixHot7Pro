package com.emrobinso.overlaycalc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest

class ChatStoreTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private var now = 1000L
    private fun store(self: String) = ChatStore(File(tmp.root, self), self) { now++ }

    private fun sync(host: ChatStore, member: ChatStore, name: String) {
        do {
            val ops = member.pendingOps("pusat", ChatStore.BATCH)
            for (o in ops) host.apply("pusat", o, member.self, name)
            val list = host.changes("pusat", member.cursor("pusat"), ChatStore.PAGE)
            member.merge("pusat", ops.map { it.oid }, list, list.lastOrNull()?.seq ?: member.cursor("pusat"))
        } while (list.size >= ChatStore.PAGE || member.pendingOps("pusat", 1).isNotEmpty())
    }

    private fun newSession(s: ChatStore, title: String): String {
        val sid = ChatStore.newId()
        assertTrue(s.act("pusat", ChatStore.Op("s", sid, title = title), "x"))
        return sid
    }

    private fun send(s: ChatStore, sid: String, text: String, reply: String = ""): String {
        val id = ChatStore.newId()
        assertTrue(s.act("pusat", ChatStore.Op("m", sid, id, text = text, reply = reply), s.self))
        return id
    }

    @Test
    fun grupTigaPerangkatDanEditSaling() {
        val h = store("pusat")
        val a = store("a")
        val b = store("b")
        val sid = newSession(h, "Umum")
        val m1 = send(h, sid, "halo\tsemua\nbaris 2")
        sync(h, a, "A")
        sync(h, b, "B")
        assertEquals("halo semua\nbaris 2", b.messages("pusat", sid).single().text)
        val m2 = send(a, sid, "hai", m1)
        assertTrue(a.message("pusat", m2)!!.pending)
        sync(h, a, "A")
        sync(h, b, "B")
        assertFalse(a.message("pusat", m2)!!.pending)
        assertEquals(m1, b.message("pusat", m2)!!.reply)
        // anggota mengedit pesan milik HP pusat
        assertTrue(b.act("pusat", ChatStore.Op("e", sid, m1, text = "diubah"), "B"))
        sync(h, b, "B")
        sync(h, a, "A")
        assertEquals("diubah", h.message("pusat", m1)!!.text)
        assertEquals("B", a.message("pusat", m1)!!.editor)
        assertEquals(2, h.messages("pusat", sid).size)
    }

    @Test
    fun sesiLamaTetapAdaDanPinTidakIkutTersinkron() {
        val h = store("pusat")
        val a = store("a")
        val s1 = newSession(h, "Satu")
        send(h, s1, "lama")
        sync(h, a, "A")
        a.pinSession("pusat", s1, true)
        val s2 = newSession(a, "Dua")
        send(a, s2, "baru")
        sync(h, a, "A")
        assertEquals(setOf("Satu", "Dua"), h.sessions().map { it.title }.toSet())
        assertEquals(s1, a.sessions().first().id)
        assertFalse(h.session("pusat", s1)!!.pinned)
        assertEquals(1, h.session("pusat", s2)!!.unread)
    }

    @Test
    fun banyakPesanDibagiHalamanDanTersimpan() {
        val h = store("pusat")
        val a = store("a")
        val sid = newSession(h, "x")
        repeat(47) { send(h, sid, "p$it") }
        sync(h, a, "A")
        assertEquals(47, store("a").messages("pusat", sid).size)
        assertEquals(47, a.unreadTotal())
        a.markRead("pusat", sid)
        assertEquals(0, a.unreadTotal())
    }

    @Test
    fun hapusHanyaLokalDanPesanBaruMembuatSesiLagi() {
        val h = store("pusat")
        val a = store("a")
        val sid = newSession(h, "x")
        send(h, sid, "satu")
        sync(h, a, "A")
        a.deleteSession("pusat", sid)
        assertTrue(a.sessions().isEmpty())
        assertEquals(1, h.messages("pusat", sid).size)
        send(h, sid, "dua")
        sync(h, a, "A")
        assertEquals("dua", a.messages("pusat", sid).single().text)
    }

    @Test
    fun riwayatVersiLamaMasukArsip() {
        val dir = tmp.newFolder("lama")
        File(dir, "index").writeText("hp:z\tHP Z\t\t0\t0\n")
        val d = MessageDigest.getInstance("SHA-256").digest("hp:z".toByteArray())
        val name = d.take(16).joinToString("") { "%02x".format(it.toInt() and 0xff) } + ".log"
        File(dir, name).writeText("${ChatStore.newId()}\t5\t0\t1\thalo\n")
        val s = ChatStore(dir, "me")
        s.importOld()
        s.importOld()
        val c = s.sessions().single()
        assertEquals("Lama: HP Z", c.title)
        assertEquals("halo", s.messages(ChatStore.ARCHIVE, c.id).single().text)
        assertFalse(s.act(ChatStore.ARCHIVE, ChatStore.Op("m", c.id, ChatStore.newId(), text = "x"), "x"))
        assertTrue(File(dir, name).exists())
    }

    @Test
    fun buktiTerikatArahDanSesi() {
        val a = ChatStore.proof("hash", "c", "sesi1")
        assertNotEquals(a, ChatStore.proof("hash", "s", "sesi1"))
        assertNotEquals(a, ChatStore.proof("hash", "c", "sesi2"))
    }
}
