package app.notulist.android

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Echte aanroep van Gemini met een verzonnen gesprek (Windows-spraakstemmen) en een nagemaakte dia.
 * Draait alleen als GEMINI_API_KEY in de omgeving staat (niet in CI). Resultaat in app/build/gemini-test/.
 */
class GeminiLiveTest {
    @Test
    fun transcribeAndSummarizeWithPhoto() = runBlocking {
        val key = System.getenv("GEMINI_API_KEY")
        assumeTrue("geen GEMINI_API_KEY: overgeslagen", !key.isNullOrBlank())
        val out = File("build/gemini-test").apply { deleteRecursively(); mkdirs() }
        File(javaClass.getResource("/gesprek.wav")!!.toURI()).copyTo(File(out, "seg_000.wav"))
        File(javaClass.getResource("/dia.jpg")!!.toURI()).copyTo(File(out, "foto_000.jpg"))
        val m = Meeting(
            id = "test", title = "Werkgroep Vredeslicht", created = System.currentTimeMillis(),
            participants = "Jan, Piet", glossary = "Vredeslicht, Park Ter Beuken",
            photos = listOf(Photo("foto_000.jpg", 15)),
        )
        val model = System.getenv("GEMINI_TEST_MODEL") ?: Settings.DEFAULT_MODEL
        val p = Processor(key!!, model, model) { println(it) }
        val transcript = p.transcribe(out, m)
        File(out, "transcriptie.md").writeText(transcript)
        val summary = p.summarize(out, m, transcript)
        File(out, "samenvatting.md").writeText(summary)
        println(transcript)
        println(summary)
        assertTrue("Vredeslicht in de transcriptie", transcript.contains("Vredeslicht"))
        assertTrue("Piet in de transcriptie", transcript.contains("Piet:"))
        assertTrue("bedrag van de dia in de samenvatting", summary.contains("5.500") || summary.contains("5500"))
        assertTrue("actiepunt voor Piet", Regex("\\*\\*Piet\\*\\*").containsMatchIn(summary))
    }
}
