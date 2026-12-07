package app.notulist.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

class CoreTest {
    @Test
    fun wavHeaderAndFix() {
        val f = File.createTempFile("seg", ".wav")
        val w = Wav.Writer(f)
        val buf = ByteArray(32000)
        w.write(buf, buf.size)
        w.close()
        assertEquals(44L + 32000, f.length())
        // onderbroken opname nabootsen: lengtes op 0, daarna herstellen
        RandomAccessFile(f, "rw").use { it.seek(0); it.write(Wav.header(0)) }
        Wav.fix(f)
        val h = ByteBuffer.wrap(f.readBytes(), 0, 44).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(36 + 32000, h.getInt(4))
        assertEquals(16000, h.getInt(24))
        assertEquals(32000, h.getInt(40))
        f.delete()
    }

    @Test
    fun namesAndPrompts() {
        assertEquals(listOf("Jan", "Piet", "An"), Prompts.names("Jan, Piet;\nAn, Jan"))
        val t = Prompts.transcribe("", "")
        assertTrue("zonder deelnemers: Spreker 1", t.contains("Spreker 1"))
        val m = Meeting(id = "x", title = "Test", created = 0, participants = "Jan, Piet", glossary = "Vredeslicht")
        val s = Prompts.summary(m, "Jan: hallo", listOf(20, null))
        assertTrue(s.contains("foto 1: 00:20"))
        assertTrue(s.contains("foto 2: niet tijdens de opname genomen"))
        assertTrue(s.contains("Aanwezig: Jan, Piet"))
        assertTrue(!Prompts.summary(m, "x", emptyList()).contains("FOTO'S"))
    }
}
