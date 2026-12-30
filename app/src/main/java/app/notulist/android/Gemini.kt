package app.notulist.android

import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder
import java.util.Base64

/**
 * Fout van Gemini. [transient]: later opnieuw proberen kan helpen (netwerk, drukte, time-out); anders ligt het aan de
 * sleutel, het model of de inhoud. [blocked]: Gemini weigerde (veiligheidsfilter); een ander model lukt dan vaak wel.
 */
class AiException(message: String, val transient: Boolean = false, val blocked: Boolean = false) : Exception(message) {
    companion object {
        /** Oorzaak van een fout (zoals in de Windows-versie): quotum, overbelast, te veel, time-out, model of netwerk. */
        fun cause(e: Throwable): String {
            val all = (e.message ?: "").replace("Netwerkfout of time-out", "")
            return when {
                e is AiException && e.blocked -> "geweigerd"
                all.startsWith("leeg antwoord") -> "leeg"
                Regex("HTTP 402\\b|quota|credits|billing", RegexOption.IGNORE_CASE).containsMatchIn(all) -> "quotum"
                Regex("HTTP 404\\b|no longer available", RegexOption.IGNORE_CASE).containsMatchIn(all) -> "model"
                Regex("HTTP 50[023]\\b|UNAVAILABLE|overloaded|high demand", RegexOption.IGNORE_CASE).containsMatchIn(all) -> "overbelast"
                Regex("HTTP 429\\b|RESOURCE_EXHAUSTED|rate limit", RegexOption.IGNORE_CASE).containsMatchIn(all) -> "te veel"
                Regex("HTTP 504\\b|time-?out|timed out|DEADLINE_EXCEEDED", RegexOption.IGNORE_CASE).containsMatchIn(all) -> "time-out"
                else -> "netwerk"
            }
        }

        /** Korte uitleg bij [cause], zonder een oorzaak te beweren die niet vaststaat. */
        fun causeText(cause: String) = when (cause) {
            "geweigerd" -> "de veiligheidsfilter van Gemini weigerde"
            "leeg" -> "Gemini gaf een leeg antwoord"
            "quotum" -> "Gemini weigert: tegoed of quotum op (aanvullen op aistudio.google.com, Billing)"
            "model" -> "het gekozen Gemini-model bestaat niet (meer); kies een ander bij Instellingen"
            "overbelast" -> "Gemini is overbelast (drukte bij Google, HTTP 503)"
            "te veel" -> "Gemini weigert tijdelijk: te veel aanvragen (HTTP 429)"
            "time-out" -> "Gemini antwoordt niet op tijd (time-out)"
            else -> "geen verbinding met Gemini"
        }
    }
}

/** Antwoord van Gemini: de tekst en de afsluitreden (STOP, MAX_TOKENS). */
data class Answer(val text: String, val finish: String) {
    val truncated: Boolean get() = finish == "MAX_TOKENS"
}

/** Google Gemini via REST (generateContent), zoals in de Windows-versie. */
object Gemini {
    fun text(t: String): JSONObject = JSONObject().put("text", t)

    fun inline(mime: String, data: ByteArray): JSONObject =
        JSONObject().put("inlineData", JSONObject().put("mimeType", mime).put("data", Base64.getEncoder().encodeToString(data)))

    /** Afsluitredenen waarbij het model weigert; een ander model lukt dan vaak wel. */
    private val REFUSED = setOf("SAFETY", "PROHIBITED_CONTENT", "BLOCKLIST", "SPII", "RECITATION", "OTHER")

    /**
     * Modellen die het overnemen als het gekozen model weigert (zoals in de Windows-versie). gemini-3.8-flash heeft strengere
     * ingebouwde controles, los van safetySettings, die soms aanslaan bij gewone vergaderingen. Google raadt dan deze twee
     * aan: https://discuss.ai.google.dev/t/197487
     */
    val FALLBACK_MODELS = listOf("gemini-3.6-flash", "gemini-3.5-flash-lite")

    /** Alle instelbare filters uit: Notulist schrijft uit wat er gezegd is, ook over gevoelige zaken. */
    fun safetyOff(): JSONArray = JSONArray().apply {
        listOf("HARASSMENT", "HATE_SPEECH", "SEXUALLY_EXPLICIT", "DANGEROUS_CONTENT", "CIVIC_INTEGRITY").forEach {
            put(JSONObject().put("category", "HARM_CATEGORY_$it").put("threshold", "OFF"))
        }
    }

    /** Alleen de tekst (een afgekapt antwoord wordt in het logboek gemeld). */
    suspend fun generate(
        key: String, model: String, parts: JSONArray, temperature: Double = 0.0,
        maxTokens: Int = 32768, timeoutSec: Int = 300, attempts: Int = 4,
    ): String = generateFull(key, model, parts, temperature, maxTokens, timeoutSec, attempts).text

    suspend fun generateFull(
        key: String, model: String, parts: JSONArray, temperature: Double = 0.0,
        maxTokens: Int = 32768, timeoutSec: Int = 300, attempts: Int = 4,
    ): Answer {
        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
            .put("generationConfig", JSONObject().put("temperature", temperature).put("maxOutputTokens", maxTokens))
            .put("safetySettings", safetyOff())
            .toString().toByteArray(Charsets.UTF_8)
        val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
        var last = ""
        var transient = false
        for (attempt in 0 until attempts) {
            val retry = attempt < attempts - 1
            try {
                val (code, txt) = post(url, key, body, timeoutSec)
                if (code !in 200..299) {
                    last = describe(code, txt)
                    transient = code == 429 && !quota(txt) || code >= 500
                    if (retry && transient) {
                        Log.write("$model: ${last.take(100)} - nieuwe poging")
                        delay(3000L * (attempt + 1) * (attempt + 1))
                        continue
                    }
                    throw AiException(friendly(code, model, last), transient)
                }
                return parse(model, txt)
            } catch (e: IOException) {
                last = "Netwerkfout of time-out: ${e.message}"
                transient = true
                if (!retry) throw AiException(last, true)
                Log.write("$model: ${last.take(100)} - nieuwe poging")
                delay(2000L * (attempt + 1))
            }
        }
        throw AiException(last, transient)
    }

    /**
     * Antwoord nakijken (zoals Ai.Finish in de Windows-versie): STOP is in orde (ook zonder tekst), MAX_TOKENS geeft de
     * afgekapte tekst terug, zonder afsluitreden is het antwoord mogelijk onvolledig (opnieuw proberen), elke andere reden
     * (SAFETY, RECITATION, ...) is een fout: daar ontbreekt tekst.
     */
    fun parse(model: String, txt: String): Answer {
        val data = JSONObject(txt)
        // de vraag (met de audio) zelf geweigerd: geen kandidaat, wel een blockReason
        data.optJSONObject("promptFeedback")?.optString("blockReason")?.takeIf { it.isNotEmpty() }?.let {
            throw AiException("$model weigerde de vraag (veiligheidsfilter, blockReason $it)", blocked = true)
        }
        val cand = data.optJSONArray("candidates")?.optJSONObject(0)
            ?: throw AiException("Geen antwoord van $model: ${(data.optJSONObject("promptFeedback")?.toString() ?: txt).take(300)}")
        val sb = StringBuilder()
        val ps = cand.optJSONObject("content")?.optJSONArray("parts") ?: JSONArray()
        for (i in 0 until ps.length()) {
            val p = ps.getJSONObject(i)
            if (!p.optBoolean("thought")) sb.append(p.optString("text"))
        }
        val text = sb.toString().trim()
        return when (val finish = cand.optString("finishReason")) {
            "STOP" -> Answer(text, finish)
            "MAX_TOKENS" -> { Log.write("$model: antwoord afgekapt (MAX_TOKENS)"); Answer(text, finish) }
            "", "FINISH_REASON_UNSPECIFIED" -> throw AiException(
                if (text.isEmpty()) "$model gaf een leeg antwoord zonder afsluitreden"
                else "$model gaf een antwoord zonder afsluitreden (${text.length} tekens); mogelijk onvolledig", true,
            )
            in REFUSED -> throw AiException("$model weigerde (veiligheidsfilter, finishReason $finish); daar ontbreekt tekst", blocked = true)
            else -> throw AiException("$model weigerde of brak af ($finish); daar ontbreekt tekst")
        }
    }

    /** "HTTP 503 UNAVAILABLE: bericht" uit een foutantwoord van Google. */
    fun describe(code: Int, body: String): String {
        var msg: String? = null
        var status: String? = null
        try {
            val err = JSONObject(body).optJSONObject("error")
            msg = err?.optString("message")?.takeIf { it.isNotEmpty() }
            status = err?.optString("status")?.takeIf { it.isNotEmpty() }
        } catch (_: Exception) { }
        val m = (msg ?: body).replace(Regex("\\s+"), " ").trim().let { if (it.length > 220) it.take(220) + "…" else it }
        return "HTTP $code${status?.let { " $it" } ?: ""}: $m"
    }

    private fun quota(body: String) = Regex("quota|credits|billing", RegexOption.IGNORE_CASE).containsMatchIn(body)

    private fun friendly(code: Int, model: String, raw: String) = when {
        code == 400 && raw.contains("API key", true) -> "De Gemini-sleutel wordt geweigerd. Kijk hem na bij Instellingen."
        code == 401 || code == 403 -> "De Gemini-sleutel wordt geweigerd (ongeldig of ingetrokken). Kijk hem na bij Instellingen."
        code == 404 -> "Het model $model bestaat niet (meer) bij Google ($raw). Kies een ander model bij Instellingen."
        code == 402 || code == 429 && quota(raw) -> "Gemini weigert: tegoed of quotum op. Vul aan op aistudio.google.com (Billing). ($raw)"
        code == 429 -> "Te veel aanvragen bij Gemini. Probeer later opnieuw. ($raw)"
        code >= 500 -> "Gemini is overbelast of tijdelijk onbereikbaar ($raw). Probeer later opnieuw."
        else -> raw
    }

    private fun post(url: URL, key: String, body: ByteArray, timeoutSec: Int): Pair<Int, String> {
        val c = url.openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"
            c.connectTimeout = 30_000
            c.readTimeout = timeoutSec * 1000
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            c.setRequestProperty("x-goog-api-key", key)
            c.setFixedLengthStreamingMode(body.size)
            c.outputStream.use { it.write(body) }
            val code = c.responseCode
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            val txt = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            return code to txt
        } catch (e: SocketTimeoutException) {
            throw IOException("time-out na $timeoutSec s", e)
        } finally {
            c.disconnect()
        }
    }

    /** Sleutel nakijken met een lichte aanvraag. null = goed, anders de fout. */
    fun checkKey(key: String): String? = try {
        val c = URL("https://generativelanguage.googleapis.com/v1beta/models?pageSize=1").openConnection() as HttpURLConnection
        c.connectTimeout = 20_000; c.readTimeout = 20_000
        c.setRequestProperty("x-goog-api-key", key)
        val code = c.responseCode
        c.disconnect()
        when (code) {
            in 200..299 -> null
            400, 401, 403 -> "de sleutel wordt geweigerd (ongeldig of ingetrokken)"
            429 -> "te veel aanvragen of tegoed op; de sleutel zelf lijkt wel geldig"
            else -> "HTTP $code"
        }
    } catch (e: Exception) {
        "geen verbinding: ${e.message}"
    }

    /** Alle Gemini-modellen die generateContent kennen, zonder "models/". Gooit bij een fout. */
    fun models(key: String): Set<String> {
        val set = HashSet<String>()
        var page: String? = null
        do {
            val u = "https://generativelanguage.googleapis.com/v1beta/models?pageSize=1000" +
                (page?.let { "&pageToken=" + URLEncoder.encode(it, "UTF-8") } ?: "")
            val c = URL(u).openConnection() as HttpURLConnection
            c.connectTimeout = 20_000; c.readTimeout = 20_000
            c.setRequestProperty("x-goog-api-key", key)
            try {
                val code = c.responseCode
                val txt = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
                if (code !in 200..299) throw AiException(describe(code, txt), code == 429 || code >= 500)
                val data = JSONObject(txt)
                val arr = data.optJSONArray("models") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val m = arr.getJSONObject(i)
                    val methods = m.optJSONArray("supportedGenerationMethods") ?: JSONArray()
                    if ((0 until methods.length()).any { methods.optString(it) == "generateContent" })
                        set.add(m.optString("name").removePrefix("models/"))
                }
                page = data.optString("nextPageToken").takeIf { it.isNotEmpty() }
            } finally {
                c.disconnect()
            }
        } while (page != null)
        return set
    }
}
