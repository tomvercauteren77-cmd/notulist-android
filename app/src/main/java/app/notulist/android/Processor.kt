package app.notulist.android

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * Transcriptie (per stuk van 3 minuten, parallel, met cache in seg_NNN.txt) en samenvatting (met de foto's).
 * Zonder Android-afhankelijkheden, zodat het ook in een gewone JVM-test draait.
 *
 * Uit de Windows-versie overgenomen: elk antwoord wordt nagekeken tegen de gemeten spraak (leeg bij spraak = mislukt,
 * veel tekst bij stilte = verzonnen), bij drukte of geen netwerk wordt tot [netWaitSec] gewacht, een stuk dat toch
 * mislukt houdt de andere niet tegen, en een afgekapt antwoord staat zichtbaar in de transcriptie.
 *
 * @param call Gemini-aanroep (model, opdracht, time-out in s); te vervangen in tests
 */
class Processor(
    private val key: String,
    private val transcribeModel: String,
    private val summaryModel: String,
    private val netWaitSec: Int = 900,
    private val retryDelayMs: Long = 30_000,
    private val strictActions: Boolean = false,
    private val call: (suspend (String, JSONArray, Int) -> Answer)? = null,
    private val progress: (String) -> Unit = {},
) {
    /** Opmerkingen bij de laatste transcriptie (ontbrekende, afgekapte of nagekeken stukken). */
    val warnings = ArrayList<String>()

    /** Verbruik: aantal aanvragen en seconden audio naar Gemini. */
    var requests = 0
        private set
    var audioSeconds = 0.0
        private set

    private suspend fun once(model: String, parts: JSONArray, timeoutSec: Int): Answer =
        call?.invoke(model, parts, timeoutSec) ?: Gemini.generateFull(key, model, parts, timeoutSec = timeoutSec)

    /** Opdracht naar [model]; weigert dat (veiligheidsfilter), dan naar de [Gemini.FALLBACK_MODELS]. [audioSec]: voor het verbruik. */
    private suspend fun gen(model: String, parts: JSONArray, timeoutSec: Int, audioSec: Double = 0.0): Answer {
        fun count() { if (audioSec > 0) synchronized(this) { requests++; audioSeconds += audioSec } }
        val refused = try {
            count()
            return once(model, parts, timeoutSec)
        } catch (e: AiException) {
            if (!e.blocked) throw e
            e
        }
        for (other in Gemini.FALLBACK_MODELS.filter { it != model }) {
            Log.write("${refused.message} - zelfde opdracht naar $other")
            try {
                count()
                return once(other, parts, timeoutSec).also { Log.write("$other: gelukt nadat $model weigerde") }
            } catch (e: AiException) {
                // weigert ook, bestaat niet (meer) of aanvaardt de opdracht niet: het volgende; netwerk en quotum gaan naar de aanroeper
                if (e.transient || AiException.cause(e) == "quotum") throw e
                Log.write("$other: ${e.message}")
            }
        }
        throw refused
    }

    /** Duur van een WAV-stuk (16 kHz, mono, 16 bit) in seconden. */
    private fun seconds(f: File) = ((f.length() - 44).coerceAtLeast(0) / 32000.0)

    /** Opnieuw proberen zolang de fout tijdelijk is (netwerk, drukte), tot [netWaitSec]; [status] meldt het wachten. */
    private suspend fun <T> withNetRetry(status: (String) -> Unit, f: suspend () -> T): T {
        val first = System.currentTimeMillis()
        while (true) {
            try {
                return f()
            } catch (e: AiException) {
                if (!e.transient || (System.currentTimeMillis() - first) / 1000 > netWaitSec) throw e
                val why = AiException.causeText(AiException.cause(e))
                Log.write("$why: ${e.message?.take(120)} - wachten")
                status("$why; nieuwe poging over ${retryDelayMs / 1000} s")
                delay(retryDelayMs)
            }
        }
    }

    suspend fun transcribe(dir: File, m: Meeting, workers: Int = 3): String = withContext(Dispatchers.IO) {
        val segs = (dir.listFiles { f -> f.name.matches(Regex("seg_\\d{3}\\.wav")) } ?: emptyArray()).sortedBy { it.name }
        if (segs.isEmpty()) throw AiException("Er is geen opname.")
        synchronized(warnings) { warnings.clear() }
        val starts = segs.runningFold(0.0) { acc, f -> acc + seconds(f) }
        val done = AtomicInteger(segs.count { File(dir, it.nameWithoutExtension + ".txt").exists() })
        val failed = AtomicInteger(0)
        fun step(extra: String = "") = progress(
            "Transcriberen: ${done.get()} van ${segs.size} stukken" +
                (if (failed.get() > 0) ", ${failed.get()} mislukt" else "") + (if (extra != "") " · $extra" else ""),
        )
        step()
        val gate = Semaphore(workers)
        val results: List<Result<String>> = supervisorScope {
            segs.mapIndexed { i, seg ->
                async {
                    runCatching {
                        val cache = File(dir, seg.nameWithoutExtension + ".txt")
                        if (cache.exists()) return@runCatching cache.readText()
                        gate.withPermit {
                            val text = transcribeSegment(seg, m, starts[i]) { step(it) }
                            cache.writeText(text)
                            done.incrementAndGet()
                            step()
                            text
                        }
                    }.onFailure {
                        Log.write("${seg.name}: mislukt: ${it.message}")
                        failed.incrementAndGet()
                        step()
                    }
                }
            }.awaitAll()
        }
        val all = results.mapNotNull { it.exceptionOrNull() }
        // een stuk dat alle modellen weigeren, houdt de rest niet tegen: het wordt aangeduid in de transcriptie (en niet
        // bewaard, zodat een volgende transcriptie het opnieuw probeert). Lukte niets, dan is het wel een fout.
        val errors = if (results.any { it.isSuccess && it.getOrThrow().trim() != "[stilte]" })
            all.filterNot { it is AiException && it.blocked } else all
        if (errors.isEmpty()) results.forEachIndexed { i, r ->
            if (r.isFailure) synchronized(warnings) {
                warnings.add("Het stuk vanaf ${Prompts.fmt(starts[i].toInt())} werd door Gemini geweigerd (veiligheidsfilter); daar ontbreekt tekst.")
            }
        }
        if (errors.isNotEmpty()) {
            val cause = AiException.causeText(AiException.cause(errors.first()))
            throw AiException(
                "${errors.size} van ${segs.size} stukken konden niet uitgeschreven worden ($cause: ${errors.first().message?.take(200)}). " +
                    "De andere zijn bewaard: tik opnieuw op Transcriberen en samenvatten om alleen die stukken te proberen.",
                errors.all { it is AiException && it.transient },
            )
        }
        Log.write("verbruik: $requests aanvragen, ${"%.1f".format(audioSeconds / 60)} min audio naar Gemini (transcriptie)")
        val sb = StringBuilder("# ${m.title}: transcriptie\n\n*${m.dateText}*\n")
        synchronized(warnings) {
            if (warnings.isNotEmpty()) sb.append("\n> ⚠ ").append(warnings.joinToString("\n> ⚠ ")).append('\n')
        }
        results.forEachIndexed { i, r ->
            val t = r.getOrElse { "> ⚠ *Geweigerd: Gemini schreef het stuk van ${Prompts.fmt(starts[i].toInt())} tot ${Prompts.fmt(starts[i + 1].toInt())} niet uit (veiligheidsfilter). Beluister de opname voor dat stuk.*" }
            if (t.trim() == "[stilte]") return@forEachIndexed
            sb.append("\n**[${Prompts.fmt(starts[i].toInt())}]**\n\n").append(t.trim()).append('\n')
        }
        sb.toString()
    }

    /** Eén stuk: zonder spraak niet versturen; het antwoord nakijken tegen de gemeten spraak. */
    private suspend fun transcribeSegment(seg: File, m: Meeting, start: Double, status: (String) -> Unit): String {
        val at = Prompts.fmt(start.toInt())
        val speech = Check.speechSeconds(seg)
        if (speech < 0.3) {
            Log.write("${seg.name}: geen spraak gemeten, niet verstuurd")
            return "[stilte]"
        }
        var lastWhy = ""
        repeat(2) { attempt ->      // een leeg antwoord bij spraak: nog één keer
            val parts = JSONArray()
                .put(Gemini.text(Prompts.transcribe(m.participants, m.glossary)))
                .put(Gemini.text("FRAGMENT:"))
                .put(Gemini.inline("audio/wav", seg.readBytes()))
            val a = withNetRetry(status) {
                gen(transcribeModel, parts, 300, seconds(seg))
            }
            val r = Check.transcript(a.text, speech)
            if (r.why != null) Log.write("${seg.name}: ${r.kind} (${r.why})")
            if (r.kind == "leeg") { lastWhy = r.why!!; return@repeat }
            var text = r.text
            if (r.kind == "weggelaten") {
                // zichtbaar laten wat weggelaten werd (regels met ">" zijn uitleg, geen gesproken tekst)
                text = "> *Weggelaten bij $at, vermoedelijk verzonnen (bijna geen spraak gemeten):* " + r.dropped!!.replace("\n", " / ")
                synchronized(warnings) { warnings.add("Bij $at stond tekst terwijl er bijna geen spraak was; die is weggelaten (zie daar).") }
            }
            if (r.kind == "verdacht") synchronized(warnings) { warnings.add("Bij $at: nakijken (${r.why}).") }
            if (a.truncated) {
                text += "\n\n> ⚠ *Afgekapt: Gemini stopte hier op de maximale lengte; de rest van dit stuk ontbreekt.*"
                synchronized(warnings) { warnings.add("Het stuk vanaf $at is afgekapt; daar ontbreekt tekst.") }
            }
            Log.write("${seg.name}: ${text.length} tekens, ${"%.0f".format(speech)} s spraak${if (attempt > 0) " (2e poging)" else ""}")
            return text
        }
        throw AiException("leeg antwoord voor het stuk vanaf $at ($lastWhy)", true)
    }

    suspend fun summarize(dir: File, m: Meeting, transcript: String): String = withContext(Dispatchers.IO) {
        progress("Samenvatten" + if (m.photos.isNotEmpty()) " (met ${m.photos.size} foto's)" else "")
        val photos = m.photos.filter { File(dir, it.file).exists() }
        val gaps = Regex("(?m)^> ⚠ \\*(Afgekapt|Geweigerd)").findAll(transcript).count()
        val parts = JSONArray().put(
            Gemini.text(
                Prompts.summary(
                    m, transcript, photos.map { it.atSec }, strictActions,
                    if (gaps > 0) "$gaps deel/delen afgekapt of ontbrekend, aangeduid met ⚠ in de transcriptie" else null,
                ),
            ),
        )
        photos.forEachIndexed { i, p ->
            parts.put(Gemini.text("Foto ${i + 1}:"))
            parts.put(Gemini.inline("image/jpeg", File(dir, p.file).readBytes()))
        }
        val a = withNetRetry({ progress("Samenvatten · $it") }) { gen(summaryModel, parts, 600) }
        if (a.truncated) a.text + "\n\n> ⚠ *De samenvatting is afgekapt (maximale lengte); kies Opnieuw samenvatten.*" else a.text
    }
}
