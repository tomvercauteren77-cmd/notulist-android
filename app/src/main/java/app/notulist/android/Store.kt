package app.notulist.android

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Een foto bij de vergadering; [atSec] = moment in de opname (null als ze niet tijdens de opname genomen werd). */
data class Photo(val file: String, val atSec: Int?)

/**
 * Een vergadering, bewaard in een eigen map: info.json, seg_000.wav… (opname in stukken van 3 minuten),
 * seg_000.txt… (transcriptie per stuk, als cache), transcriptie.md, samenvatting.md en foto_000.jpg….
 */
data class Meeting(
    val id: String,
    val title: String,
    val created: Long,
    val participants: String = "",
    val glossary: String = "",
    val notes: String = "",
    val photos: List<Photo> = emptyList(),
    val seconds: Int = 0,
    val status: String = STATUS_NEW,
    val error: String = "",
) {
    fun toJson(): JSONObject = JSONObject()
        .put("titel", title).put("aangemaakt", created).put("deelnemers", participants)
        .put("woordenlijst", glossary).put("notities", notes).put("seconden", seconds)
        .put("status", status).put("fout", error)
        .put("fotos", JSONArray(photos.map { p -> JSONObject().put("bestand", p.file).put("op", p.atSec ?: JSONObject.NULL) }))

    val dateText: String get() = SimpleDateFormat("dd-MM-yyyy HH:mm", Locale.ROOT).format(Date(created))

    companion object {
        const val STATUS_NEW = "nieuw"
        const val STATUS_RECORDING = "opname"
        const val STATUS_RECORDED = "opgenomen"
        const val STATUS_PROCESSING = "verwerken"
        const val STATUS_DONE = "klaar"
        const val STATUS_FAILED = "fout"

        fun fromJson(id: String, o: JSONObject) = Meeting(
            id = id,
            title = o.optString("titel"),
            created = o.optLong("aangemaakt"),
            participants = o.optString("deelnemers"),
            glossary = o.optString("woordenlijst"),
            notes = o.optString("notities"),
            seconds = o.optInt("seconden"),
            status = o.optString("status", STATUS_NEW),
            error = o.optString("fout"),
            photos = o.optJSONArray("fotos")?.let { a ->
                (0 until a.length()).map { i ->
                    val p = a.getJSONObject(i)
                    Photo(p.getString("bestand"), if (p.isNull("op")) null else p.getInt("op"))
                }
            } ?: emptyList(),
        )
    }
}

object Store {
    private lateinit var root: File
    private val _version = MutableStateFlow(0)
    /** Verhoogt bij elke wijziging, zodat schermen opnieuw laden. */
    val version: StateFlow<Int> = _version

    fun init(filesDir: File) {
        root = File(filesDir, "vergaderingen").apply { mkdirs() }
    }

    fun dir(id: String) = File(root, id)

    fun list(): List<Meeting> =
        (root.listFiles() ?: emptyArray()).filter { File(it, "info.json").exists() }
            .mapNotNull { load(it.name) }.sortedByDescending { it.created }

    fun load(id: String): Meeting? = try {
        Meeting.fromJson(id, JSONObject(File(dir(id), "info.json").readText()))
    } catch (e: Exception) {
        Log.write("vergadering $id lezen: ${e.message}")
        null
    }

    fun create(title: String): Meeting {
        val now = System.currentTimeMillis()
        val base = SimpleDateFormat("yyyy-MM-dd HHmm", Locale.ROOT).format(Date(now))
        var id = base
        var n = 2
        while (dir(id).exists()) id = "$base-${n++}"
        dir(id).mkdirs()
        val m = Meeting(id = id, title = title, created = now)
        save(m)
        Log.write("vergadering aangemaakt: $id")
        return m
    }

    @Synchronized
    fun save(m: Meeting) {
        val f = File(dir(m.id), "info.json")
        val tmp = File(dir(m.id), "info.json.tmp")
        tmp.writeText(m.toJson().toString(2))
        if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        _version.value++
    }

    /** Wijzigt de bewaarde versie (opnieuw ingelezen, zodat gelijktijdige wijzigingen niet verloren gaan). */
    @Synchronized
    fun update(id: String, change: (Meeting) -> Meeting): Meeting? {
        val m = load(id) ?: return null
        val n = change(m)
        save(n)
        return n
    }

    /** Na een afgebroken app: "opname" of "verwerken" zonder lopende dienst terugzetten. */
    fun recoverStale(recording: String?, processing: String?) {
        for (m in list()) {
            if (m.status == Meeting.STATUS_RECORDING && m.id != recording) {
                segments(m.id).forEach { Wav.fix(it) }
                val total = segments(m.id).sumOf { ((it.length() - 44) / Wav.BYTES_PER_SEC).toInt() }
                save(m.copy(status = Meeting.STATUS_RECORDED, seconds = total))
                Log.write("opname ${m.id} was onderbroken; ${Prompts.fmt(total)} bewaard")
            } else if (m.status == Meeting.STATUS_PROCESSING && m.id != processing) {
                save(m.copy(status = Meeting.STATUS_FAILED, error = "De verwerking werd onderbroken. Probeer opnieuw."))
            }
        }
    }

    fun delete(id: String) {
        dir(id).deleteRecursively()
        Log.write("vergadering verwijderd: $id")
        _version.value++
    }

    fun segments(id: String): List<File> =
        (dir(id).listFiles { f -> f.name.matches(Regex("seg_\\d{3}\\.wav")) } ?: emptyArray()).sortedBy { it.name }

    fun text(id: String, name: String): String = File(dir(id), name).let { if (it.exists()) it.readText() else "" }

    fun writeText(id: String, name: String, text: String) {
        File(dir(id), name).writeText(text)
        _version.value++
    }
}
