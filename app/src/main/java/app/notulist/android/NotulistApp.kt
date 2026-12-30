package app.notulist.android

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import java.io.File

class NotulistApp : Application() {
    companion object {
        const val CHANNEL_REC = "opname"
        const val CHANNEL_PROC = "verwerken"
        const val SHARE_DIR = "delen"
    }

    override fun onCreate() {
        super.onCreate()
        val version = packageManager.getPackageInfo(packageName, 0).versionName ?: "?"
        Log.init(filesDir, version)
        Store.init(filesDir)
        Settings.init(this)
        File(cacheDir, SHARE_DIR).deleteRecursively()     // Word-bestanden van een vorige keer delen
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            Log.crash("thread ${t.name}", e)
            prev?.uncaughtException(t, e)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannels(
            listOf(
                NotificationChannel(CHANNEL_REC, "Opname", NotificationManager.IMPORTANCE_LOW),
                NotificationChannel(CHANNEL_PROC, "Verwerken", NotificationManager.IMPORTANCE_DEFAULT),
            )
        )
    }
}
