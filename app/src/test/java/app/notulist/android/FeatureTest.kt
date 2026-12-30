package app.notulist.android

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.PI
import kotlin.math.sin

/** Analysetekst weren, stukken al tijdens de opname uitschrijven, en Word-bestanden. */
class FeatureTest {
    private fun speech(seconds: Double) = ByteArray((seconds * Wav.RATE).toInt() * 2).also { b ->
        for (i in 0 until b.size / 2) {
            val s = if ((i / 2400) % 3 != 2) (6000 * sin(2 * PI * 220 * i / Wav.RATE)).toInt() else (i * 7919 % 13) - 6
            b[2 * i] = s.toByte(); b[2 * i + 1] = (s shr 8).toByte()
        }
    }

    private fun wav(dir: File, name: String, sec: Double) = File(dir, name).also { f ->
        val d = speech(sec); val w = Wav.Writer(f); w.write(d, d.size); w.close()
    }

    private val meeting = Meeting(id = "x", title = "Test", created = 0, participants = "Jan, An")

    @Test
    fun analysisIsRecognised() {
        val a = "The user wants a literal transcription of the audio.\nSpeakers: Jan, An\nAudio segment analysis:\nJan: Goedemorgen.\nJan: Goedemorgen."
        assertEquals("analyse", Check.transcript(a, 60.0).kind)
        assertEquals("analyse", Check.transcript("**Audio segment analysis:**\nJan: Hallo.", 60.0).kind)
        assertEquals("analyse", Check.transcript("Jan: Hallo.\n\nFinal transcript:\nJan: Hallo.", 60.0).kind)
        // wat iemand echt zegt, blijft gewoon staan
        for (ok in listOf(
            "Jan: The user wants a literal transcription.", "An: De segment analysis: die is klaar.",
            "Jan: Het final transcript volgt morgen.", "The user wants a bigger button, zei hij.",
        )) assertEquals(ok, "ok", Check.transcript(ok, 60.0).kind)
    }

    @Test
    fun analysisIsAskedOnceMore() = runBlocking<Unit> {
        val dir = Files.createTempDirectory("vergadering").toFile()
        val seg = wav(dir, "seg_000.wav", 20.0)
        val bad = "The user wants a literal transcription.\nJan: Goedemorgen."
        val asked = ArrayList<Boolean>()
        var always = false
        val p = Processor("k", "t", "s", call = { _, parts, _ ->
            asked.add(parts.toString().contains("tweede weergave"))
            Answer(if (always || asked.size == 1) bad else "Jan: Goedemorgen.", "STOP")
        })
        assertEquals("Jan: Goedemorgen.", p.segment(seg, meeting, 0.0))
        assertEquals("de tweede keer met een uitdrukkelijke opdracht", listOf(false, true), asked)
        assertTrue(p.warnings.isEmpty())
        // blijft het zo: niets weggooien, wel een opmerking, die ook na het heropenen van de cache blijft
        Processor.clear(dir); always = true; asked.clear()
        assertEquals(bad, p.segment(seg, meeting, 0.0))
        assertEquals(2, asked.size)
        val q = Processor("k", "t", "s", call = { _, _, _ -> error("niet opnieuw vragen") })
        assertTrue(q.transcribe(dir, meeting).contains("eigen uitleg of analyse"))
        dir.deleteRecursively()
    }

    @Test
    fun segmentsFromDuringTheRecordingAreReused() = runBlocking<Unit> {
        val dir = Files.createTempDirectory("vergadering").toFile()
        val first = wav(dir, "seg_000.wav", 8.0)
        var calls = 0
        val call: suspend (String, org.json.JSONArray, Int) -> Answer = { _, _, _ -> calls++; Answer("Jan: Goedemorgen allemaal.", "STOP") }
        Processor("k", "t", "s", netWaitSec = 0, attempts = 2, call = call).segment(first, meeting, 0.0)
        wav(dir, "seg_001.wav", 5.0)
        val t = Processor("k", "t", "s", call = call).transcribe(dir, meeting)
        assertEquals("het eerste stuk niet opnieuw versturen", 2, calls)
        assertEquals(2, Regex("Goedemorgen").findAll(t).count())
        assertEquals(0, Processor.outdated(dir, meeting))
        assertEquals("spaties tellen niet", 0, Processor.outdated(dir, meeting.copy(participants = "Jan,An")))
        assertEquals(2, Processor.outdated(dir, meeting.copy(participants = "Jan, An, Piet")))
        Processor.clear(dir)
        assertEquals(listOf("seg_000.wav", "seg_001.wav"), dir.list()!!.sorted())
        dir.deleteRecursively()
    }

    @Test
    fun noWaitingDuringTheRecording() = runBlocking<Unit> {
        val dir = Files.createTempDirectory("vergadering").toFile()
        val seg = wav(dir, "seg_000.wav", 8.0)
        var calls = 0
        val p = Processor("k", "t", "s", netWaitSec = 0, call = { _, _, _ -> calls++; throw AiException("HTTP 503 UNAVAILABLE", true) })
        val t0 = System.currentTimeMillis()
        val e = runCatching { p.segment(seg, meeting, 0.0) }.exceptionOrNull()
        assertTrue(e is AiException && e.transient)
        assertEquals(1, calls)
        assertTrue(System.currentTimeMillis() - t0 < 5000)
        assertFalse(Processor.cache(seg).exists())
        val empty = Processor("k", "t", "s", call = { _, _, _ -> Answer("", "STOP") })
        assertEquals("leeg", AiException.cause(runCatching { empty.segment(seg, meeting, 0.0) }.exceptionOrNull()!!))
        dir.deleteRecursively()
    }

    private suspend fun until(what: String, ok: () -> Boolean) {
        repeat(200) { if (ok()) return; kotlinx.coroutines.delay(25) }
        org.junit.Assert.fail("te lang gewacht: $what")
    }

    @Test
    fun liveTranscriber() = runBlocking<Unit> {
        val root = Files.createTempDirectory("app").toFile()
        Store.init(root)
        val id = Store.create("Live").id
        val dir = Store.dir(id)
        var offline = false
        var slow = false
        val calls = java.util.concurrent.atomic.AtomicInteger()
        LiveTranscriber.enabled = { true }
        LiveTranscriber.processor = {
            Processor("k", "t", "s", netWaitSec = 0, call = { _, _, _ ->
                calls.incrementAndGet()
                if (offline) throw AiException("Netwerkfout of time-out: geen internet", true)
                if (slow) Thread.sleep(600)         // zoals een echte aanvraag: niet te onderbreken
                Answer("Jan: Goedemorgen allemaal.", "STOP")
            })
        }
        fun cached(n: Int) = Processor.cache(File(dir, "seg_%03d.wav".format(n))).exists()
        LiveTranscriber.start(id, 0)
        wav(dir, "seg_000.wav", 5.0); LiveTranscriber.segmentClosed(0)
        until("stuk 1") { LiveTranscriber.state.value.done == 1 }
        assertTrue(cached(0))
        // geen netwerk: één aanvraag, een bericht, en bij het volgende stuk allebei
        offline = true
        wav(dir, "seg_001.wav", 5.0); LiveTranscriber.segmentClosed(1)
        until("bericht") { LiveTranscriber.state.value.message.contains("geen verbinding") }
        assertEquals(2, calls.get())
        offline = false
        wav(dir, "seg_002.wav", 5.0); LiveTranscriber.segmentClosed(2)
        until("stuk 2 en 3") { LiveTranscriber.state.value.done == 3 }
        assertEquals("", LiveTranscriber.state.value.message)
        // stoppen terwijl een aanvraag loopt: die wordt afgewacht en bewaard, niet nog eens verstuurd
        slow = true
        wav(dir, "seg_003.wav", 5.0); LiveTranscriber.segmentClosed(3)
        until("aanvraag 5") { calls.get() == 5 }
        LiveTranscriber.stop(id)
        LiveTranscriber.finish(id)
        assertTrue(cached(3))
        assertEquals(5, calls.get())
        Processor("k", "t", "s", call = { _, _, _ -> error("alles was al klaar") }).transcribe(dir, Store.load(id)!!)
        // een geweigerde sleutel stopt de rest van deze opname
        LiveTranscriber.processor = { Processor("k", "t", "s", netWaitSec = 0, call = { _, _, _ -> calls.incrementAndGet(); throw AiException("De Gemini-sleutel wordt geweigerd.") }) }
        LiveTranscriber.start(id, 4)
        wav(dir, "seg_004.wav", 5.0); LiveTranscriber.segmentClosed(4)
        until("gestopt") { LiveTranscriber.state.value.message.contains("gestopt") }
        LiveTranscriber.segmentClosed(5)
        kotlinx.coroutines.delay(150)
        assertEquals(6, calls.get())
        LiveTranscriber.finish(id)
        root.deleteRecursively()
    }

    private fun unzip(b: ByteArray): Map<String, String> = ZipInputStream(ByteArrayInputStream(b)).use { z ->
        generateSequence { z.nextEntry }.associate { it.name to z.readBytes().toString(Charsets.UTF_8) }
    }

    @Test
    fun wordFile() {
        val md = """
            ### Kernpunten
            - Budget **€ 1.200** & <zaal> "B"
              - detail
            ### Stappen
            1. Een
            2. Twee

            Tussentekst met *cursief*.

            1. Opnieuw één
            | Wie | Wat |
            |---|---|
            | Jan | offerte |
            > ⚠ *Afgekapt: rest ontbreekt.*
        """.trimIndent() + "\nVreemd\u0001teken 😀"
        val bytes = Docx.build(md, "Overleg: *plan*", "30-12-2026 · Jan, An")
        val parts = unzip(bytes)
        val f = DocumentBuilderFactory.newInstance()
        parts.forEach { (_, x) -> f.newDocumentBuilder().parse(ByteArrayInputStream(x.toByteArray())) }
        val doc = parts["word/document.xml"]!!
        assertTrue(doc.contains("<w:rPr><w:b/></w:rPr><w:t xml:space=\"preserve\">€ 1.200</w:t>"))
        assertTrue(doc.contains("&amp; &lt;zaal&gt;") && doc.contains("Vreemdteken 😀") && !doc.contains("**"))
        assertTrue("tweede lijst begint opnieuw bij 1", doc.contains("w:numId w:val=\"2\"") && doc.contains("w:numId w:val=\"3\""))
        assertTrue(doc.contains("<w:tbl>") && !doc.contains("---"))
        assertEquals("a-b-c", Docx.fileName("a/b:c"))
        assertEquals("Vergadering", Docx.fileName(" ... "))
        File("build/word-test").mkdirs()
        File("build/word-test/proef.docx").writeBytes(bytes)
    }
}
