package app.notulist.android

import org.json.JSONArray

/**
 * Controles uit de Windows-versie (Health): bestaan de gekozen modellen nog bij Google, en lukt een echte
 * proeftranscriptie van een kort gesproken zinnetje (assets/proefzin.wav)? Zo blijkt een verdwenen model meteen,
 * en niet pas na de vergadering.
 */
object ModelCheck {
    /** Resultaat van de controle bij het opstarten (één keer per start van de app); null = nog niet gedaan. */
    @Volatile var result: List<Check.Missing>? = null
        private set

    /** Gekozen modellen die niet meer bestaan. Zonder netwerk of bij drukte: niets te melden (geen valse waarschuwing). */
    fun run(): List<Check.Missing> {
        val key = Settings.geminiKey ?: return emptyList()
        val list = try {
            Check.missingModels(Gemini.models(key), Settings.transcribeModel, Settings.summaryModel)
        } catch (e: Exception) {
            Log.write("modellen nakijken: niet gelukt: ${e.message?.take(150)}")
            result = emptyList()        // niet bij elke terugkeer naar het overzicht opnieuw proberen
            return emptyList()
        }
        list.forEach { Log.write("model ${it.model} (${it.role}) bestaat niet meer; voorstel: ${it.replacement ?: "geen"}") }
        result = list
        return list
    }

    /** Woorden die in de proeftranscriptie terug moeten komen (minstens 3 van de 4). */
    private val EXPECTED = listOf("proef", "transcriptie", "notulist", "zonnig")

    fun transcriptOk(text: String) = EXPECTED.count { text.lowercase().contains(it) } >= 3

    /** Volledige test (knop Testen in Instellingen): sleutel, modellen en een echte proeftranscriptie. */
    suspend fun full(key: String, sample: ByteArray): List<String> {
        val out = ArrayList<String>()
        Gemini.checkKey(key)?.let { return listOf("⚠ Sleutel: $it") }
        out.add("✓ De sleutel werkt.")
        val missing = try {
            Check.missingModels(Gemini.models(key), Settings.transcribeModel, Settings.summaryModel)
        } catch (e: Exception) {
            out.add("⚠ Modellen nakijken lukt niet: ${e.message?.take(150)}"); null
        }
        missing?.forEach {
            out.add("⚠ Het model ${it.model} (${it.role}) bestaat niet meer bij Google." + (it.replacement?.let { r -> " Voorstel: $r." } ?: ""))
        }
        if (missing != null) {
            result = missing
            if (missing.isEmpty()) out.add("✓ De gekozen modellen bestaan.")
        }
        if (missing?.any { it.role == "transcriptie" } == true) return out
        val parts = JSONArray()
            .put(Gemini.text("Schrijf letterlijk uit wat er in deze opname in het Nederlands gezegd wordt. Alleen de tekst, zonder sprekernamen, tijden of uitleg."))
            .put(Gemini.inline("audio/wav", sample))
        try {
            val t = Gemini.generate(key, Settings.transcribeModel, parts, maxTokens = 1024, timeoutSec = 60, attempts = 2)
            Log.write("proeftranscriptie (${Settings.transcribeModel}): $t")
            out.add(if (transcriptOk(t)) "✓ Proeftranscriptie met ${Settings.transcribeModel} gelukt." else "⚠ Proeftranscriptie onverwacht: \"${t.take(120)}\"")
        } catch (e: Exception) {
            out.add("⚠ Proeftranscriptie mislukt: ${e.message?.take(200)}")
        }
        return out
    }
}
