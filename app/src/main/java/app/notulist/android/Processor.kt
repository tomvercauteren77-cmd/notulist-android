package app.notulist.android

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * Transcriptie (per stuk van 3 minuten, parallel, met cache in seg_NNN.txt) en samenvatting (met de foto's).
 * Zonder Android-afhankelijkheden, zodat het ook in een gewone JVM-test draait.
 */
class Processor(
    private val key: String,
    private val transcribeModel: String,
    private val summaryModel: String,
    private val progress: (String) -> Unit = {},
) {
    /** Duur van een WAV-stuk (16 kHz, mono, 16 bit) in seconden. */
    private fun seconds(f: File) = ((f.length() - 44).coerceAtLeast(0) / 32000.0)

    suspend fun transcribe(dir: File, m: Meeting, workers: Int = 3): String = withContext(Dispatchers.IO) {
        val segs = (dir.listFiles { f -> f.name.matches(Regex("seg_\\d{3}\\.wav")) } ?: emptyArray()).sortedBy { it.name }
        if (segs.isEmpty()) throw AiException("Er is geen opname.")
        val starts = segs.runningFold(0.0) { acc, f -> acc + seconds(f) }
        val done = AtomicInteger(segs.count { File(dir, it.nameWithoutExtension + ".txt").exists() })
        progress("Transcriberen: ${done.get()} van ${segs.size} stukken")
        val gate = Semaphore(workers)
        val texts = coroutineScope {
            segs.map { seg ->
                async {
                    val cache = File(dir, seg.nameWithoutExtension + ".txt")
                    if (cache.exists()) return@async cache.readText()
                    gate.withPermit {
                        val parts = JSONArray()
                            .put(Gemini.text(Prompts.transcribe(m.participants, m.glossary)))
                            .put(Gemini.text("FRAGMENT:"))
                            .put(Gemini.inline("audio/wav", seg.readBytes()))
                        val t = Gemini.generate(key, transcribeModel, parts)
                        cache.writeText(t)
                        Log.write("${seg.name}: ${t.length} tekens")
                        progress("Transcriberen: ${done.incrementAndGet()} van ${segs.size} stukken")
                        t
                    }
                }
            }.awaitAll()
        }
        val sb = StringBuilder("# ${m.title}: transcriptie\n\n*${m.dateText}*\n")
        texts.forEachIndexed { i, t ->
            if (t.trim() == "[stilte]") return@forEachIndexed
            sb.append("\n**[${Prompts.fmt(starts[i].toInt())}]**\n\n").append(t.trim()).append('\n')
        }
        sb.toString()
    }

    suspend fun summarize(dir: File, m: Meeting, transcript: String): String = withContext(Dispatchers.IO) {
        progress("Samenvatten" + if (m.photos.isNotEmpty()) " (met ${m.photos.size} foto's)" else "")
        val photos = m.photos.filter { File(dir, it.file).exists() }
        val parts = JSONArray().put(Gemini.text(Prompts.summary(m, transcript, photos.map { it.atSec })))
        photos.forEachIndexed { i, p ->
            parts.put(Gemini.text("Foto ${i + 1}:"))
            parts.put(Gemini.inline("image/jpeg", File(dir, p.file).readBytes()))
        }
        Gemini.generate(key, summaryModel, parts, timeoutSec = 600)
    }
}
