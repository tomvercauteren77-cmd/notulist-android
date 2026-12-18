package app.notulist.android

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Logboek in filesDir/notulist.log (vanaf 2 MB wordt het oude notulist.vorige.log). Te bekijken in Instellingen. */
object Log {
    private var file: File? = null

    fun init(filesDir: File, version: String) {
        file = File(filesDir, "notulist.log")
        file?.let { f ->
            if (f.exists() && f.length() > 2_000_000) f.renameTo(File(filesDir, "notulist.vorige.log"))
        }
        write("===== Notulist (Android) $version gestart, Android ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT}), ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")
    }

    @Synchronized
    fun write(line: String) {
        val stamp = SimpleDateFormat("dd-MM HH:mm:ss", Locale.ROOT).format(Date())
        try { android.util.Log.i("Notulist", line) } catch (_: RuntimeException) { }   // in een JVM-test bestaat android.util.Log niet
        try { file?.appendText("$stamp $line\n") } catch (_: Exception) { }
    }

    fun crash(where: String, e: Throwable) {
        write("!!!!! ONVERWACHTE FOUT ($where): ${e.javaClass.name}: ${e.message}\n${e.stackTraceToString().take(4000)}")
    }

    fun read(): String = file?.takeIf { it.exists() }?.readText()?.takeLast(30_000) ?: "(leeg)"
}
