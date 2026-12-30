package app.notulist.android

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

data class LiveState(val meetingId: String? = null, val done: Int = 0, val message: String = "")

/**
 * Transcribeert afgewerkte stukken van 3 minuten al tijdens de opname (instelling, standaard uit), één voor één. De tekst
 * komt in dezelfde cache (seg_NNN.txt) als de gewone verwerking; die doet daarna alleen wat nog ontbreekt.
 * Een fout houdt de opname nooit tegen: het stuk blijft liggen voor het volgende stuk of voor de verwerking achteraf.
 */
object LiveTranscriber {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(LiveState())
    val state: StateFlow<LiveState> = _state

    /** Te vervangen in tests. */
    internal var enabled: () -> Boolean = { Settings.liveTranscribe }

    /** Eén korte poging per stuk: bij drukte of zonder netwerk later opnieuw, zodat er geen stroom van aanvragen ontstaat. */
    internal var processor: () -> Processor? = {
        Settings.geminiKey?.let { Processor(it, Settings.transcribeModel, Settings.summaryModel, netWaitSec = 0, attempts = 2) }
    }

    private val jobs = HashMap<String, Job>()         // ook gestopte opnames, zolang hun laatste aanvraag nog loopt
    @Volatile private var signal: Channel<Unit>? = null
    @Volatile private var closed = 0

    private fun show(id: String, change: (LiveState) -> LiveState) = _state.update { if (it.meetingId == id) change(it) else it }

    /** Bij het begin van de opname; [first] = nummer van het eerste stuk van deze opname. */
    @Synchronized
    fun start(id: String, first: Int) {
        val previous = jobs[id]
        closed = first
        val ch = Channel<Unit>(Channel.CONFLATED)
        signal = ch
        _state.value = LiveState(id)
        jobs[id] = scope.launch {
            previous?.cancelAndJoin()
            val tries = HashMap<Int, Int>()
            for (x in ch) {
                if (!enabled()) continue
                try {
                    if (!work(id, first, tries)) break
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.write("tijdens de opname: ${e.javaClass.simpleName}: ${e.message?.take(150)}")
                }
            }
        }
    }

    /** Stuk [index] is volledig weggeschreven. */
    fun segmentClosed(index: Int) {
        closed = index + 1
        signal?.trySend(Unit)
    }

    /** Einde van de opname: geen nieuwe stukken meer. Een aanvraag die al onderweg is, loopt af en wordt bewaard. */
    @Synchronized
    fun stop(id: String) {
        jobs[id]?.cancel()
        signal = null
    }

    /** Alle afgewerkte stukken zonder transcriptie. false = stoppen voor deze opname (sleutel, model of quotum). */
    private suspend fun work(id: String, first: Int, tries: HashMap<Int, Int>): Boolean {
        val dir = Store.dir(id)
        var i = first
        while (i < closed) {
            val n = i++
            val seg = File(dir, "seg_%03d.wav".format(n))
            if (!seg.exists() || Processor.cache(seg).exists() || (tries[n] ?: 0) >= 2) continue
            val m = Store.load(id) ?: return false      // met de deelnemers en woordenlijst van dit moment
            val p = processor() ?: return false
            val start = (0 until n).sumOf { Processor.seconds(File(dir, "seg_%03d.wav".format(it))) }
            try {
                p.segment(seg, m, start)
                show(id) { LiveState(id, it.done + 1) }
                Log.write("${seg.name}: uitgeschreven tijdens de opname")
            } catch (e: AiException) {
                Log.write("${seg.name} tijdens de opname: ${e.message?.take(150)}")
                val cause = AiException.cause(e)
                if (cause == "quotum" || !e.transient && !e.blocked) {
                    show(id) { it.copy(message = "Transcriberen tijdens de opname is gestopt: ${e.message?.take(150)}") }
                    return false
                }
                if (e.transient && cause != "leeg") {
                    show(id) { it.copy(message = "${AiException.causeText(cause)}; de rest volgt later.") }
                    return true
                }
                tries[n] = if (e.blocked) 2 else (tries[n] ?: 0) + 1
            }
        }
        return true
    }

    /**
     * Stoppen voor de gewone verwerking begint. Een aanvraag die al onderweg is, wordt afgewacht en bewaard (anders zou
     * datzelfde stuk twee keer betaald worden); daarna start er geen nieuwe meer.
     */
    suspend fun finish(id: String) {
        synchronized(this) { jobs.remove(id) }?.cancelAndJoin()
        _state.update { if (it.meetingId == id) LiveState() else it }
    }
}
