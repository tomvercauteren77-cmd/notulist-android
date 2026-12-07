package app.notulist.android

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager

class NotulistApp : Application() {
    companion object {
        const val CHANNEL_REC = "opname"
        const val CHANNEL_PROC = "verwerken"
    }

    override fun onCreate() {
        super.onCreate()
        val version = packageManager.getPackageInfo(packageName, 0).versionName ?: "?"
        Log.init(filesDir, version)
        Store.init(filesDir)
        Settings.init(this)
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
