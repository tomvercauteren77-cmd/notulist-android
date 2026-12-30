package app.notulist.android

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.annotation.RequiresPermission
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import kotlin.math.abs

data class RecState(
    val meetingId: String? = null,
    val running: Boolean = false,
    val paused: Boolean = false,
    val seconds: Int = 0,
    val level: Float = 0f,
    val error: String = "",
    /** Opname loopt, maar er komt niets binnen (microfoon afgedekt of door een andere app ingenomen). */
    val warning: String = "",
)

/**
 * Neemt op in een voorgronddienst (ook met het scherm uit): AudioRecord 16 kHz mono, in WAV-stukken van 3 minuten
 * (seg_000.wav, seg_001.wav, …). Opnieuw opnemen in dezelfde vergadering gaat verder met het volgende stuk.
 */
class RecorderService : Service() {
    companion object {
        const val SEGMENT_SECONDS = 180
        private const val EXTRA_ID = "id"
        private const val ACTION_STOP = "app.notulist.android.STOP"
        private val _state = MutableStateFlow(RecState())
        val state: StateFlow<RecState> = _state

        fun start(ctx: Context, meetingId: String) =
            ContextCompat.startForegroundService(ctx, Intent(ctx, RecorderService::class.java).putExtra(EXTRA_ID, meetingId))

        fun stop(ctx: Context) = ctx.stopService(Intent(ctx, RecorderService::class.java))

        fun setPaused(p: Boolean) {
            if (_state.value.running) {
                _state.value = _state.value.copy(paused = p)
                Log.write(if (p) "opname gepauzeerd" else "opname hervat")
            }
        }

        /** Huidige positie in de opname (seconden), voor de tijd van een foto. null als er niet opgenomen wordt. */
        fun position(meetingId: String): Int? = _state.value.takeIf { it.running && it.meetingId == meetingId }?.seconds
    }

    @Volatile private var run = false
    private var openIntent: PendingIntent? = null

    private fun notification(text: String): Notification = NotificationCompat.Builder(this, NotulistApp.CHANNEL_REC)
        .setSmallIcon(R.drawable.ic_stat_mic)
        .setContentTitle("Notulist neemt op")
        .setContentText(text)
        .setStyle(NotificationCompat.BigTextStyle().bigText(text))
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setContentIntent(openIntent)
        .addAction(
            0, "Stoppen",
            PendingIntent.getService(
                this, 1, Intent(this, RecorderService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
            ),
        )
        .build()

    /** Na Stoppen in de melding: bevestigen dat de opname bewaard is. */
    private fun notifySaved() {
        val n = NotificationCompat.Builder(this, NotulistApp.CHANNEL_REC)
            .setSmallIcon(R.drawable.ic_stat_mic)
            .setContentTitle("Opname gestopt en bewaard")
            .setContentText("Tik om ze in Notulist te verwerken")
            .setContentIntent(openIntent)
            .setAutoCancel(true)
            .build()
        try { NotificationManagerCompat.from(this).notify(4, n) } catch (_: SecurityException) { }
    }

    /** Melding bijwerken (bv. met een waarschuwing over de microfoon). */
    private fun notify(text: String) {
        try { NotificationManagerCompat.from(this).notify(1, notification(text)) } catch (_: SecurityException) { }
    }
    private var thread: Thread? = null
    private var wake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            if (run) {
                Log.write("opname gestopt via de melding")
                run = false
                thread?.join(3000)
                notifySaved()
            }
            stopSelf()
            return START_NOT_STICKY
        }
        val id = intent?.getStringExtra(EXTRA_ID)
        if (id == null || run) return START_NOT_STICKY
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        openIntent = open
        val n = notification("Tik om terug te gaan naar de vergadering")
        ServiceCompat.startForeground(
            this, 1, n,
            if (Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0,
        )
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            _state.value = RecState(error = "Geen toestemming voor de microfoon.")
            stopSelf()
            return START_NOT_STICKY
        }
        wake = (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "notulist:opname").apply { acquire(6 * 3600_000L) }
        NotificationManagerCompat.from(this).cancel(4)
        run = true
        thread = Thread({ loop(id) }, "opname").apply { start() }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        run = false
        thread?.join(3000)
        wake?.takeIf { it.isHeld }?.release()
        super.onDestroy()
    }

    @SuppressLint("MissingPermission")
    private fun loop(id: String) {
        val dir = Store.dir(id)
        val existing = Store.segments(id)
        existing.forEach { Wav.fix(it) }
        var index = existing.size
        val baseSeconds = existing.sumOf { ((it.length() - 44) / Wav.BYTES_PER_SEC).toInt() }
        var rec: AudioRecord? = null
        var writer: Wav.Writer? = null
        try {
            val min = AudioRecord.getMinBufferSize(Wav.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            rec = record(min)
            if (rec.state != AudioRecord.STATE_INITIALIZED) throw IllegalStateException("microfoon kon niet geopend worden")
            rec.startRecording()
            Store.update(id) { it.copy(status = Meeting.STATUS_RECORDING) }
            Log.write("opname gestart: $id (stuk ${index + 1})")
            _state.value = RecState(meetingId = id, running = true, seconds = baseSeconds)
            LiveTranscriber.start(id, index)
            val buf = ByteArray(Wav.BYTES_PER_SEC / 10)   // 100 ms
            var written = 0L                               // bytes in deze sessie
            var silentReads = 0
            var lastSignal = System.currentTimeMillis()
            var reads = 0
            var silenced = false
            var shownWarning = ""
            while (run) {
                val n = rec.read(buf, 0, buf.size)
                if (n <= 0) {
                    if (++silentReads > 50) throw IllegalStateException("microfoon geeft geen gegevens (fout $n)")
                    Thread.sleep(20)
                    continue
                }
                silentReads = 0
                var peak = 0
                for (i in 0 until n / 2) {
                    val s = abs((buf[2 * i].toInt() and 0xff) or (buf[2 * i + 1].toInt() shl 8))
                    if (s > peak) peak = s
                }
                val st = _state.value
                val now = System.currentTimeMillis()
                if (peak > 40 || st.paused) lastSignal = now
                // Android geeft de microfoon aan een andere app (bv. een telefoongesprek): wij krijgen dan stilte
                if (Build.VERSION.SDK_INT >= 29 && ++reads % 10 == 0)
                    silenced = try { rec.activeRecordingConfiguration?.isClientSilenced == true } catch (_: Exception) { false }
                val kind = when {
                    st.paused -> ""
                    silenced -> "bezet"
                    now - lastSignal > 30_000 -> "stil"
                    else -> ""
                }
                val warning = when (kind) {
                    "bezet" -> "Een andere app (bv. een telefoongesprek) gebruikt de microfoon: dit deel wordt stil opgenomen."
                    "stil" -> "Al ${(now - lastSignal) / 1000} s geen signaal van de microfoon. Is hij afgedekt, of gebruikt een andere app hem?"
                    else -> ""
                }
                if (kind != shownWarning) {
                    Log.write(if (kind == "") "microfoon: signaal terug" else "microfoon: $warning")
                    notify(
                        when (kind) {
                            "bezet" -> "⚠ Een andere app gebruikt de microfoon: dit deel wordt stil opgenomen."
                            "stil" -> "⚠ Geen signaal van de microfoon. Is hij afgedekt?"
                            else -> "Tik om terug te gaan naar de vergadering"
                        },
                    )
                }
                shownWarning = kind
                if (!st.paused) {
                    if (writer == null) writer = Wav.Writer(File(dir, "seg_%03d.wav".format(index)))
                    writer.write(buf, n)
                    written += n
                    if (writer.bytes >= SEGMENT_SECONDS.toLong() * Wav.BYTES_PER_SEC) {
                        writer.close(); writer = null; index++
                        LiveTranscriber.segmentClosed(index - 1)
                    }
                }
                _state.value = st.copy(
                    level = (peak / 32768f).coerceIn(0f, 1f), seconds = baseSeconds + (written / Wav.BYTES_PER_SEC).toInt(), warning = warning,
                )
            }
        } catch (e: Exception) {
            Log.crash("opname", e)
            _state.value = _state.value.copy(error = "Opname mislukt: ${e.message}")
        } finally {
            try { writer?.close() } catch (_: Exception) { }
            try { rec?.stop() } catch (_: Exception) { }
            rec?.release()
            LiveTranscriber.stop(id)
            val total = Store.segments(id).sumOf { ((it.length() - 44) / Wav.BYTES_PER_SEC).toInt() }
            Store.update(id) { it.copy(status = Meeting.STATUS_RECORDED, seconds = total) }
            Log.write("opname gestopt: $id, ${Prompts.fmt(total)} in ${Store.segments(id).size} stukken")
            val err = _state.value.error
            _state.value = RecState(error = err)
            run = false
            stopSelf()
        }
    }

    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    private fun record(min: Int) = AudioRecord(
        MediaRecorder.AudioSource.MIC, Wav.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
        maxOf(min * 4, Wav.BYTES_PER_SEC),
    )
}
