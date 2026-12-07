package app.notulist.android

import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.util.Base64

class AiException(message: String, val transient: Boolean = false) : Exception(message)

/** Google Gemini via REST (generateContent), zoals in de Windows-versie. */
object Gemini {
    fun text(t: String): JSONObject = JSONObject().put("text", t)

    fun inline(mime: String, data: ByteArray): JSONObject =
        JSONObject().put("inlineData", JSONObject().put("mimeType", mime).put("data", Base64.getEncoder().encodeToString(data)))

    suspend fun generate(
        key: String, model: String, parts: JSONArray, temperature: Double = 0.0,
        maxTokens: Int = 32768, timeoutSec: Int = 300, attempts: Int = 4,
    ): String {
        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
            .put("generationConfig", JSONObject().put("temperature", temperature).put("maxOutputTokens", maxTokens))
            .toString().toByteArray(Charsets.UTF_8)
        val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
        var last = ""
        var transient = false
        for (attempt in 0 until attempts) {
            val retry = attempt < attempts - 1
            try {
                val (code, txt) = post(url, key, body, timeoutSec)
                if (code !in 200..299) {
                    last = "HTTP $code: ${txt.take(300)}"
                    transient = code == 429 || code >= 500
                    if (retry && transient) {
                        Log.write("$model: ${last.take(100)} - nieuwe poging")
                        delay(3000L * (attempt + 1) * (attempt + 1))
                        continue
                    }
                    throw AiException(friendly(code, last), transient)
                }
                val data = JSONObject(txt)
                val cand = data.optJSONArray("candidates")?.optJSONObject(0)
                    ?: throw AiException("Geen antwoord van $model: ${(data.optJSONObject("promptFeedback")?.toString() ?: txt).take(300)}")
                val sb = StringBuilder()
                val ps = cand.optJSONObject("content")?.optJSONArray("parts") ?: JSONArray()
                for (i in 0 until ps.length()) {
                    val p = ps.getJSONObject(i)
                    if (!p.optBoolean("thought")) sb.append(p.optString("text"))
                }
                if (cand.optString("finishReason") == "MAX_TOKENS") Log.write("$model: antwoord afgekapt (MAX_TOKENS)")
                return sb.toString().trim()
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

    private fun friendly(code: Int, raw: String) = when (code) {
        400 -> if (raw.contains("API key", true)) "De Gemini-sleutel wordt geweigerd. Kijk hem na bij Instellingen." else raw
        401, 403 -> "De Gemini-sleutel wordt geweigerd (ongeldig of ingetrokken). Kijk hem na bij Instellingen."
        429 -> "Te veel aanvragen of tegoed op bij Gemini. Probeer later opnieuw."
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
}
