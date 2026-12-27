package com.emrobinso.overlaycalc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AiAndTemplateTest {
    private val providers = AiCore.defaultProviders()
    private fun provider(name: String) = providers.first { it.name == name }

    @Test
    fun alamatChatPerPenyedia() {
        assertEquals("http://localhost:3001/api/v1/chat/completions", AiCore.chatUrl(provider("freellmapi")))
        assertEquals("https://api.anthropic.com/v1/messages", AiCore.chatUrl(provider("Anthropic")))
        assertEquals("http://localhost:11434/api/chat", AiCore.chatUrl(provider("Ollama (lokal)")))
    }

    @Test
    fun keyTidakDikirimLewatHttpPublik() {
        assertNull(AiCore.urlProblem("http://localhost:3001/v1", true))
        assertNull(AiCore.urlProblem("http://192.168.1.5:3001/v1", true))
        assertNull(AiCore.urlProblem("https://contoh.com/v1", true))
        assertNotNull(AiCore.urlProblem("http://contoh.com/v1", true))
        assertNotNull(AiCore.urlProblem("http://10.contoh.com/v1", true))
        assertNotNull(AiCore.urlProblem("htttp://localhost:3001/v1", true))
    }

    @Test
    fun riwayatDiawaliPenggunaDanBergantian() {
        val t = AiCore.turns(
            listOf(ChatMessage(false, "x"), ChatMessage(true, "a"), ChatMessage(true, "b"), ChatMessage(false, "c"))
        )
        assertEquals(listOf(ChatMessage(true, "a\n\nb"), ChatMessage(false, "c")), t)
    }

    @Test
    fun salinNodeDanAnakSatuTingkat() {
        val m = MindMap.parse("<map><node TEXT=\"A\"><node TEXT=\"B\"><node TEXT=\"C\"/></node><node TEXT=\"D\"/></node></map>")
        assertEquals("A", m.copyText(m.root, false))
        assertEquals("A\n- B\n- D", m.copyText(m.root, true))
    }

    @Test
    fun favoritMaksimalLima() {
        var fav = emptyList<String>()
        MindTemplates.all.take(6).forEach { fav = MindTemplates.toggleFavorite(fav, it.id) }
        assertEquals(5, fav.size)
        assertEquals(4, MindTemplates.toggleFavorite(fav, fav.first()).size)
    }

    @Test
    fun idTemplateUnik() {
        assertEquals(MindTemplates.all.size, MindTemplates.all.map { it.id }.toSet().size)
        assertTrue(MindTemplates.all.any { it.video })
    }
}
