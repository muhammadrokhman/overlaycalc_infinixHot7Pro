package com.emrobinso.overlaycalc

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

class ResumeTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val data = ByteArray(200_000) { (it * 31 % 251).toByte() }

    private fun chunks(from: Int, to: Int): () -> ByteArray {
        var at = from
        return {
            if (at >= to) throw IOException("putus")
            val n = minOf(7000, to - at)
            val b = data.copyOfRange(at, at + n)
            at += n
            b
        }
    }

    @Test
    fun interruptedTransferContinuesAndMatchesSource() {
        val src = tmp.newFile("src").apply { writeBytes(data) }
        val size = data.size.toLong()
        val part = Resume.Part(tmp.newFolder("parts"), "hp|a.bin")

        assertEquals(0L, part.offsetFor(size, 5L))
        try {
            Resume.receive(part.file, 0, size, chunks(0, 70_000)) {}
        } catch (e: IOException) {
        }
        assertEquals(70_000L, part.offsetFor(size, 5L))

        val got = Resume.receive(part.file, 70_000, size, chunks(70_000, data.size)) {}
        assertEquals(Resume.send(src, 70_000, size) { _, _ -> }, got)
        assertArrayEquals(data, part.file.readBytes())
    }

    @Test
    fun changedSourceStartsOver() {
        val part = Resume.Part(tmp.newFolder("parts"), "hp|a.bin")
        part.offsetFor(100, 1)
        part.file.writeBytes(ByteArray(40))
        assertEquals(40L, part.offsetFor(100, 1))
        assertEquals(0L, part.offsetFor(100, 2))
        assertEquals(false, part.file.exists())
    }
}
