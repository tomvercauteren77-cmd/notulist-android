package app.notulist.android

import java.io.File
import java.io.RandomAccessFile
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Controles uit de Windows-versie (Util.CheckTranscript, Health): hoeveel spraak er in een stuk zit, of het antwoord van
 * Gemini daarbij past, en welk model een verdwenen model kan vervangen.
 */
object Check {
    /** Minder dan zoveel seconden spraak: een leeg antwoord is dan gewoon stilte. */
    const val LITTLE_SPEECH = 2.0

    /**
     * Seconden aanhoudende klank in een WAV-stuk (16 kHz mono 16 bit): frames van 30 ms boven de ruis (3x het 10e
     * percentiel, minstens 0,002), alleen in reeksen van minstens 150 ms. Grof, maar genoeg om "geen spraak" te herkennen.
     */
    fun speechSeconds(f: File): Double {
        if (!f.exists() || f.length() <= 44) return 0.0
        val bytes = ByteArray((f.length() - 44).toInt())
        RandomAccessFile(f, "r").use { it.seek(44); it.readFully(bytes) }
        return speechSeconds(bytes)
    }

    fun speechSeconds(pcm: ByteArray): Double {
        val frame = 480                                    // 30 ms bij 16 kHz
        val n = pcm.size / 2 / frame
        if (n == 0) return 0.0
        val rms = DoubleArray(n)
        for (i in 0 until n) {
            var sum = 0.0
            for (j in 0 until frame) {
                val k = 2 * (i * frame + j)
                val s = ((pcm[k].toInt() and 0xff) or (pcm[k + 1].toInt() shl 8)).toShort() / 32768.0
                sum += s * s
            }
            rms[i] = sqrt(sum / frame)
        }
        val floor = rms.sortedArray()[n / 10]
        val thr = max(floor * 3, 0.002)
        var voiced = 0
        var run = 0
        for (r in rms) {
            if (r > thr) run++ else { if (run >= 5) voiced += run; run = 0 }
        }
        if (run >= 5) voiced += run
        return voiced * 0.03
    }

    /**
     * Antwoord van Gemini nakijken tegen de gemeten spraak (zoals Util.CheckTranscript in de Windows-versie).
     * kind: ok | stil | leeg (mislukt: leeg bij spraak) | ruis | weggelaten (veel tekst bij geen spraak: verzonnen) |
     * analyse (Engelse uitleg van het model zelf in plaats van alleen de gesproken tekst) |
     * verdacht (veel tekst voor weinig spraak, of herhaalde zinnen weggelaten). [dropped]: de weggelaten tekst.
     */
    data class Result(val text: String, val kind: String, val why: String? = null, val dropped: String? = null)

    /**
     * Uitleg van het model zelf ("The user wants a literal transcription…", "Audio segment analysis:"), soms gevolgd door
     * een tweede weergave van hetzelfde gesprek. Alleen aan het begin van een regel zonder sprekernaam: wat iemand in de
     * vergadering zegt ("Jan: The user wants…"), telt niet.
     */
    private val ANALYSIS = Regex(
        "^[\\s*#>_-]*(?:the user (?:wants|wanted|asks|asked|requests|requested|is asking)\\b[^\\n]*\\btranscri|" +
            "(?:audio )?(?:segment|fragment) analysis[\\s*_]*:|" +
            "(?:final|literal|verbatim) (?:transcript|transcription)[\\s*_]*:[\\s*_]*$)",
        setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE),
    )

    fun hasAnalysis(text: String) = ANALYSIS.containsMatchIn(text)

    fun transcript(text: String, speech: Double): Result {
        var t = text.trim()
        val known = speech >= 0
        if (t.isEmpty())
            return if (known && speech < LITTLE_SPEECH) Result("[stilte]", "stil")
            else Result("", "leeg", "leeg antwoord voor een stuk met spraak")
        if (Regex("^\\[?stilte]?\\.?$", RegexOption.IGNORE_CASE).matches(t))
            return if (known && speech >= LITTLE_SPEECH) Result("[stilte]", "ruis", "[stilte] bij ${"%.1f".format(speech)} s gemeten spraak")
            else Result("[stilte]", "stil")
        // een AI in een lus herhaalt dezelfde zin: na twee keer weglaten
        val kept = ArrayList<String>()
        val seen = HashMap<String, Int>()
        var dropped = 0
        val splitter = Regex("(?<=[.!?…]['\"»”’)]?)\\s+(?=[\\p{Lu}\"'«“‘(])")
        for (l in t.split('\n')) {
            val lm = Regex("^([^:\\n]{1,40}:\\s*)?(.*)$").find(l)!!
            val label = lm.groupValues[1]
            val sentences = lm.groupValues[2].split(splitter)
            val keep = ArrayList<String>()
            for (s in sentences) {
                val key = s.lowercase().replace(Regex("[^\\p{L}\\p{N} ]"), "").trim()
                if (key.split(' ').count { it.isNotEmpty() } >= 4) {
                    val c = (seen[key] ?: 0) + 1
                    seen[key] = c
                    if (c > 2) { dropped++; continue }
                }
                keep.add(s)
            }
            if (keep.isNotEmpty() || sentences.all { it.isBlank() }) kept.add(label + keep.joinToString(" "))
        }
        t = kept.joinToString("\n").trim()
        val words = t.replace(Regex("(?m)^[^:\\n]{1,40}:\\s*"), "").replace(Regex("\\[[^]]*]"), " ")
            .split(' ', '\n', '\t').count { it.isNotEmpty() }
        val sp = "%.1f".format(speech)
        if (known && speech < 0.5 && words > 20) return Result("[stilte]", "weggelaten", "$words woorden bij $sp s gemeten spraak", t)
        if (hasAnalysis(t)) return Result(t, "analyse", "uitleg of analyse van het model in de tekst")
        if (known && words > 12 + speech * 6) return Result(t, "verdacht", "$words woorden bij $sp s gemeten spraak")
        if (dropped > 0) return Result(t, "verdacht", "$dropped herhaalde zin(nen) weggelaten")
        return Result(t, "ok")
    }

    /** Gemini-modellen van nieuw naar oud: vervanging als een model niet (meer) beschikbaar is. */
    val PREFERRED = listOf("gemini-3.8-flash", "gemini-3.7-flash", "gemini-3.6-flash", "gemini-3.5-flash", "gemini-flash-latest")

    /** Vervanging voor een model dat niet (meer) bestaat: het standaardmodel als dat er is, anders het nieuwste beschikbare. */
    fun replacement(broken: String, available: Set<String>): String? =
        (listOf(Settings.DEFAULT_MODEL) + PREFERRED).firstOrNull { it != broken && it in available }

    /** Gekozen modellen die niet (meer) in de lijst van Google staan: (rol, model, voorstel). */
    data class Missing(val role: String, val model: String, val replacement: String?)

    fun missingModels(available: Set<String>, transcribe: String, summary: String): List<Missing> =
        listOf("transcriptie" to transcribe, "samenvatting" to summary)
            .filter { (_, m) -> m.isNotEmpty() && m !in available }
            .map { (role, m) -> Missing(role, m, replacement(m, available)) }
}
