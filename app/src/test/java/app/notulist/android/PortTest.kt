package app.notulist.android

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.sin

/** Wat uit de Windows-versie overgenomen werd: controles op het antwoord, wachten bij drukte, modellen, opdrachten. */
class PortTest {
    private fun pcm(seconds: Double, amp: Double): ByteArray {
        val n = (seconds * Wav.RATE).toInt()
        val b = ByteArray(n * 2)
        for (i in 0 until n) {
            // "spraak": toon die aan- en uitgaat (lettergrepen), plus wat ruis
            val on = (i / 2400) % 3 != 2
            val v = (if (on) amp * sin(2 * PI * 220 * i / Wav.RATE) else 0.0) + (Math.random() - 0.5) * 0.0004
            val s = (v * 32767).toInt().coerceIn(-32768, 32767)
            b[2 * i] = s.toByte(); b[2 * i + 1] = (s shr 8).toByte()
        }
        return b
    }

    private fun wav(dir: File, name: String, data: ByteArray) = File(dir, name).also { f ->
        val w = Wav.Writer(f); w.write(data, data.size); w.close()
    }

    @Test
    fun speechMeasurement() {
        assertTrue(Check.speechSeconds(pcm(10.0, 0.0)) < 0.3)
        val s = Check.speechSeconds(pcm(10.0, 0.2))
        assertTrue("ongeveer 2/3 van 10 s spraak, gemeten $s", s in 5.0..8.0)
    }

    @Test
    fun transcriptChecks() {
        assertEquals("stil", Check.transcript("", 0.5).kind)
        assertEquals("leeg", Check.transcript("", 30.0).kind)
        assertEquals("ruis", Check.transcript("[stilte]", 30.0).kind)
        val made = (1..30).joinToString(" ") { "woord$it" }
        val w = Check.transcript("Jan: $made", 0.1)
        assertEquals("weggelaten", w.kind)
        assertTrue(w.dropped!!.contains("woord30"))
        assertEquals("ok", Check.transcript("Jan: Goedemorgen allemaal, we beginnen.", 20.0).kind)
        val loop = Check.transcript("Jan: Dit is een zin die herhaalt. Dit is een zin die herhaalt. Dit is een zin die herhaalt. Dit is een zin die herhaalt.", 60.0)
        assertEquals("verdacht", loop.kind)
        assertEquals(2, Regex("herhaalt").findAll(loop.text).count())
    }

    @Test
    fun answerParsing() {
        fun body(finish: String?, text: String) =
            """{"candidates":[{"content":{"parts":[{"text":"$text"}]}${finish?.let { ",\"finishReason\":\"$it\"" } ?: ""}}]}"""
        assertEquals("Jan: hallo", Gemini.parse("m", body("STOP", "Jan: hallo")).text)
        assertTrue(Gemini.parse("m", body("MAX_TOKENS", "Jan: half")).truncated)
        try { Gemini.parse("m", body(null, "Jan: hal")); fail() } catch (e: AiException) { assertTrue(e.transient) }
        try { Gemini.parse("m", body("SAFETY", "")); fail() } catch (e: AiException) { assertFalse(e.transient) }
        assertEquals("overbelast", AiException.cause(AiException(Gemini.describe(503, """{"error":{"status":"UNAVAILABLE","message":"high demand"}}"""))))
        assertEquals("time-out", AiException.cause(AiException("Netwerkfout of time-out: time-out na 300 s")))
        assertEquals("model", AiException.cause(AiException("Het model x bestaat niet (meer) bij Google (HTTP 404 NOT_FOUND: ...)")))
        assertEquals("quotum", AiException.cause(AiException("HTTP 429 RESOURCE_EXHAUSTED: quota exceeded")))
    }

    @Test
    fun models() {
        val avail = setOf("gemini-3.5-flash", "gemini-3.8-flash")
        assertEquals("gemini-3.8-flash", Check.replacement("gemini-2.5-pro", avail))
        assertEquals("gemini-3.5-flash", Check.replacement("gemini-3.8-flash", avail))
        val miss = Check.missingModels(avail, "gemini-2.5-pro", "gemini-3.8-flash")
        assertEquals(1, miss.size)
        assertEquals("transcriptie", miss[0].role)
        assertTrue(ModelCheck.transcriptOk("Dit is een proef van de transcriptie met Notulist."))
        assertFalse(ModelCheck.transcriptOk("Hallo"))
    }

    @Test
    fun strictActionsPrompt() {
        val m = Meeting(id = "x", title = "T", created = 0)
        assertTrue(Prompts.summary(m, "x", emptyList()).contains("Neem ALLE toezeggingen op"))
        assertTrue(Prompts.summary(m, "x", emptyList(), strictActions = true).contains("Twijfel je, dan is het geen actiepunt"))
        assertTrue(Prompts.summary(m, "x", emptyList(), incomplete = "1 deel afgekapt").contains("Onvolledige transcriptie"))
    }

    @Test
    fun refusalGoesToOtherModels() = runBlocking<Unit> {
        try { Gemini.parse("m", """{"promptFeedback":{"blockReason":"OTHER"}}"""); fail() } catch (e: AiException) { assertTrue(e.blocked) }
        try { Gemini.parse("m", """{"candidates":[{"content":{},"finishReason":"SAFETY"}]}"""); fail() } catch (e: AiException) {
            assertTrue(e.blocked && !e.transient)
            assertEquals("geweigerd", AiException.cause(e))
        }
        assertEquals(5, Gemini.safetyOff().length())

        val dir = Files.createTempDirectory("geweigerd").toFile()
        wav(dir, "seg_000.wav", pcm(6.0, 0.2))
        wav(dir, "seg_001.wav", pcm(7.0, 0.2))          // langer: zo herkent de nep-Gemini dit stuk
        val second = File(dir, "seg_001.wav").length()
        val m = Meeting(id = "x", title = "Test", created = 0, participants = "Jan")
        val asked = java.util.Collections.synchronizedList(ArrayList<String>())
        var refusing = setOf("gemini-3.8-flash")
        var all = false
        fun processor() = Processor("k", "gemini-3.8-flash", "gemini-3.8-flash", netWaitSec = 5, retryDelayMs = 10, call = { model, parts, _ ->
            val audio = parts.optJSONObject(2)?.optJSONObject("inlineData")?.optString("data")?.length ?: 0
            val isSecond = audio > (second - 1000) * 4 / 3
            if (isSecond) asked.add(model)
            if ((isSecond || all) && model in refusing) throw AiException("$model weigerde", blocked = true)
            Answer("Jan: Goedemorgen, we beginnen met de begroting.", "STOP")
        })

        // alleen het gekozen model weigert: het volgende neemt over, de transcriptie is volledig
        val p = processor()
        val ok = p.transcribe(dir, m)
        assertEquals(listOf("gemini-3.8-flash", "gemini-3.6-flash"), asked.toList())
        assertEquals(2, Regex("Goedemorgen").findAll(ok).count())
        assertTrue(p.warnings.isEmpty())
        assertEquals("elke aanvraag telt mee", 3, p.requests)

        // alle modellen weigeren één stuk: aangeduid, de rest gaat door, en een volgende keer wordt het opnieuw geprobeerd
        File(dir, "seg_001.txt").delete(); asked.clear()
        refusing = setOf("gemini-3.8-flash") + Gemini.FALLBACK_MODELS
        val part = processor().transcribe(dir, m)
        assertEquals(listOf("gemini-3.8-flash", "gemini-3.6-flash", "gemini-3.5-flash-lite"), asked.toList())
        assertEquals(1, Regex("Goedemorgen").findAll(part).count())
        assertTrue(part, part.contains("> ⚠ *Geweigerd: ") && part.contains("van 00:06 tot 00:13"))
        assertFalse(File(dir, "seg_001.txt").exists())

        // alles geweigerd: een fout met de juiste oorzaak, geen lege transcriptie
        File(dir, "seg_000.txt").delete(); all = true
        try { processor().transcribe(dir, m); fail() } catch (e: AiException) {
            assertTrue(e.message!!, e.message!!.startsWith("2 van 2 stukken") && e.message!!.contains("veiligheidsfilter"))
        }
        dir.deleteRecursively()
    }

    @Test
    fun processorWaitsCachesAndContinues() = runBlocking<Unit> {
        val dir = Files.createTempDirectory("vergadering").toFile()
        wav(dir, "seg_000.wav", pcm(6.0, 0.2))
        wav(dir, "seg_001.wav", pcm(6.0, 0.0))          // stil: niet versturen
        wav(dir, "seg_002.wav", pcm(7.0, 0.2))          // langer: zo herkent de nep-Gemini dit stuk
        val m = Meeting(id = "x", title = "Test", created = 0, participants = "Jan")
        val calls = AtomicInteger()
        val busy = AtomicInteger(2)
        var thirdFails = true
        val third = File(dir, "seg_002.wav").length()
        // de eerste twee aanvragen: overbelast (wachten en opnieuw); het derde stuk mislukt de eerste keer blijvend.
        // Op de volgorde van de stukken wordt niet gerekend: die ligt bij parallelle verwerking niet vast.
        val p = Processor(
            "k", "t", "s", netWaitSec = 60, retryDelayMs = 10,
            call = { model, parts, _ ->
                calls.incrementAndGet()
                val audio = parts.optJSONObject(2)?.optJSONObject("inlineData")?.optString("data")?.length ?: 0
                val isThird = audio > (third - 1000) * 4 / 3
                when {
                    model == "s" -> Answer("### Kernpunten\n- ok", "STOP")
                    busy.getAndDecrement() > 0 -> throw AiException("HTTP 503 UNAVAILABLE: high demand", true)
                    isThird && thirdFails -> { thirdFails = false; throw AiException("HTTP 400: kapot", false) }
                    else -> Answer("Jan: Goedemorgen, we beginnen met de begroting.", "STOP")
                }
            },
        )
        try { p.transcribe(dir, m, workers = 1); fail("één stuk mislukt: de verwerking moet mislukken") } catch (e: AiException) {
            assertTrue(e.message!!, e.message!!.startsWith("1 van 3 stukken"))
        }
        assertTrue("het gelukte stuk is bewaard", File(dir, "seg_000.txt").exists())
        assertEquals("[stilte]", File(dir, "seg_001.txt").readText())
        val before = calls.get()
        val t = p.transcribe(dir, m, workers = 1)
        assertEquals("alleen het mislukte stuk opnieuw", before + 1, calls.get())
        assertEquals(2, Regex("Goedemorgen").findAll(t).count())
        assertTrue(p.summarize(dir, m, t).contains("Kernpunten"))
        dir.deleteRecursively()
    }
}
