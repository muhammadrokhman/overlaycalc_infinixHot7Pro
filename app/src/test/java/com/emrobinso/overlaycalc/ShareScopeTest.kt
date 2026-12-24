package com.emrobinso.overlaycalc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class ShareScopeTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun file(dir: File, rel: String): File {
        val f = File(dir, rel)
        f.parentFile?.mkdirs()
        f.writeText("x")
        return f
    }

    @Test
    fun onlyFilesInsideSharedFolder() {
        val data = tmp.newFolder("data")
        val vault = File(data, "brankas").apply { mkdirs() }
        val shared = tmp.newFolder("sdcard", "Foto")
        file(shared, "a.jpg")
        file(shared, "sub/b.jpg")
        file(shared, ".rahasia")
        file(shared.parentFile!!, "luar.txt")
        Files.createSymbolicLink(File(shared, "tautan").toPath(), File(shared.parentFile, "luar.txt").toPath())
        val s = ShareScope(shared, vault, data)

        assertNotNull(s.resolve("a.jpg"))
        assertNotNull(s.resolve("sub/b.jpg"))
        assertNull(s.resolve("../luar.txt"))
        assertNull(s.resolve("sub/../../luar.txt"))
        assertNull(s.resolve("tautan"))
        assertNull(s.resolve(".rahasia"))
        assertNull(s.resolve(""))
        assertEquals(setOf("a.jpg", "sub/b.jpg"), s.walk(100).map { s.relOf(it) }.toSet())
        assertEquals(1, s.walk(1).size)
    }

    @Test
    fun subfolderOfVaultKeepsVaultPathsAndBlocksSiblings() {
        val data = tmp.newFolder("data")
        val vault = File(data, "brankas").apply { mkdirs() }
        file(vault, "Dibagikan/A/1.txt")
        file(vault, "Dibagikan/B/2.txt")
        val s = ShareScope(File(vault, "Dibagikan/A"), vault, data)

        assertEquals(listOf("Dibagikan/A/1.txt"), s.walk(100).map { s.relOf(it) })
        assertNotNull(s.resolve("Dibagikan/A/1.txt"))
        assertNull(s.resolve("Dibagikan/B/2.txt"))
        assertNull(s.resolve("Dibagikan/A/../B/2.txt"))
    }

    @Test
    fun appPrivateDataIsNeverShared() {
        val data = tmp.newFolder("data")
        val vault = File(data, "brankas").apply { mkdirs() }
        file(data, "sync.servers")
        val s = ShareScope(data, vault, data)

        assertFalse(s.valid)
        assertNull(s.resolve("sync.servers"))
        assertEquals(0, s.walk(100).size)
    }
}
