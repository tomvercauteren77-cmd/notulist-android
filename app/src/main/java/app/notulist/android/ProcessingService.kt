package app.notulist.android

import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

data class ProcState(val meetingId: String? = null, val step: String = "")

/**
 * Verwerkt een vergadering in een voorgronddienst, zodat het doorgaat als de app naar de achtergrond gaat:
 * transcriptie (tenzij [EXTRA_SUMMARY_ONLY] en er al een transcriptie is) en daarna de samenvatting.
 */
class ProcessingService : Service() {
    companion object {
        private const val EXTRA_ID = "id"
        private const val EXTRA_SUMMARY_ONLY = "alleen_samenvatting"
        private const val EXTRA_REDO = "opnieuw"
        private val _state = MutableStateFlow(ProcState())
        val state: StateFlow<ProcState> = _state

        fun start(ctx: Context, meetingId: String, summaryOnly: Boolean = false, redo: Boolean = false) = ContextCompat.startForegroundService(
            ctx, Intent(ctx, ProcessingService::class.java).putExtra(EXTRA_ID, meetingId)
                .putExtra(EXTRA_SUMMARY_ONLY, summaryOnly).putExtra(EXTRA_REDO, redo),
        )
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Houdt de telefoon wakker: met het scherm uit kan Android de verwerking anders vertragen of stilleggen. */
    private var wake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    private fun notification(text: String, done: Boolean = false) =
        NotificationCompat.Builder(this, NotulistApp.CHANNEL_PROC)
            .setSmallIcon(R.drawable.ic_stat_mic)
            .setContentTitle(if (done) "Notulist" else "Notulist verwerkt de vergadering")
            .setContentText(text)
            .setOngoing(!done)
            .setAutoCancel(done)
            .setContentIntent(
                PendingIntent.getActivity(
                    this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                    PendingIntent.FLAG_IMMUTABLE,
                )
            )
            .build()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val id = intent?.getStringExtra(EXTRA_ID) ?: return START_NOT_STICKY
        val summaryOnly = intent.getBooleanExtra(EXTRA_SUMMARY_ONLY, false)
        val redo = intent.getBooleanExtra(EXTRA_REDO, false)
        ServiceCompat.startForeground(
            this, 2, notification("Bezig…"),
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
        )
        if (_state.value.meetingId != null) return START_NOT_STICKY   // er loopt al een verwerking
        _state.value = ProcState(id, "Bezig…")
        // met een bovengrens, zodat een fout in de app de batterij nooit blijft belasten
        wake = (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "notulist:verwerken").apply { setReferenceCounted(false); acquire(4 * 3600_000L) }
        scope.launch {
            var result = ""
            try {
                val key = Settings.geminiKey ?: throw AiException("Geen Gemini-sleutel. Vul hem in bij Instellingen.")
                LiveTranscriber.finish(id)        // een stuk dat nog onderweg is: afwachten, niet dubbel versturen
                if (redo) Processor.clear(Store.dir(id))
                Store.segments(id).forEach { Wav.fix(it) }
                val m0 = Store.update(id) { it.copy(status = Meeting.STATUS_PROCESSING, error = "") } ?: return@launch
                val p = Processor(key, Settings.transcribeModel, Settings.summaryModel, strictActions = Settings.actionsStrict) { step ->
                    _state.value = ProcState(id, step)
                    NotificationManagerCompat.from(this@ProcessingService).let { nm ->
                        try { nm.notify(2, notification(step)) } catch (_: SecurityException) { }
                    }
                }
                val dir = Store.dir(id)
                var transcript = Store.text(id, "transcriptie.md")
                if (!summaryOnly || transcript.isBlank()) {
                    transcript = p.transcribe(dir, m0)
                    Store.writeText(id, "transcriptie.md", transcript)
                }
                val m1 = Store.load(id) ?: m0     // foto's of notities kunnen intussen gewijzigd zijn
                val summary = p.summarize(dir, m1, transcript)
                Store.writeText(id, "samenvatting.md", summary)
                Store.update(id) { it.copy(status = Meeting.STATUS_DONE) }
                Log.write("verwerkt: $id")
                result = if (p.warnings.isEmpty()) "De samenvatting is klaar."
                else "De samenvatting is klaar; ${p.warnings.size} opmerking(en) bovenaan de transcriptie."
            } catch (e: Exception) {
                if (e is AiException) Log.write("verwerken mislukt: ${e.message}") else Log.crash("verwerken", e)
                val msg = (e as? AiException)?.message ?: "${e.javaClass.simpleName}: ${e.message}"
                Store.update(id) { it.copy(status = Meeting.STATUS_FAILED, error = msg) }
                result = "Verwerken mislukt: $msg"
            } finally {
                _state.value = ProcState()
                ServiceCompat.stopForeground(this@ProcessingService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                try { NotificationManagerCompat.from(this@ProcessingService).notify(3, notification(result, done = true)) } catch (_: SecurityException) { }
                releaseWake()
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun releaseWake() {
        wake?.takeIf { it.isHeld }?.release()
        wake = null
    }

    override fun onDestroy() {
        scope.cancel()
        releaseWake()
        super.onDestroy()
    }
}
