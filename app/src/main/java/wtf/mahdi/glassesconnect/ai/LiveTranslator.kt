package wtf.mahdi.glassesconnect.ai

import org.json.JSONObject
import wtf.mahdi.glassesconnect.protocol.GlassesCommands
import wtf.mahdi.glassesconnect.protocol.RecordAudio
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/** Live translation state for the UI. */
data class TranslateState(
    val phase: Phase = Phase.Idle,
    val target: String = "",
    /** Finished lines, oldest first (last [LiveTranslator.MAX_LINES]). */
    val lines: List<Line> = emptyList(),
    /** Line being heard / translated now. */
    val current: Line? = null,
    val error: String? = null,
) {
    enum class Phase { Idle, Starting, Running, Reconnecting }
    data class Line(val heard: String, val translation: String)
    val active get() = phase != Phase.Idle
}

/**
 * Live translation: glasses AI Interpreter mic → Gemini Live interpreter → translated speech as media (A2DP to the glasses).
 * Device-verified stream (analysis/commands.md, "AI Interpreter mic stream"): RecordRequest type 3 start → voice channel
 * packets b1 0x43, mSBC, ~33/s, until type 3 stop. The glasses send no END packet and no RecordStatus, so a
 * [STALL_S] watchdog detects a stopped stream.
 * Gemini session: no tools, NO_INTERRUPTION (new speech must not cut the running translation), sliding-window
 * compression and session resumption, so a session can run longer than one Live connection (goAway → reconnect).
 * Echo (glasses mic hears the translation): handled by the prompt only ([TranslatorPrompt]).
 */
class LiveTranslator(
    private val settings: () -> AiSettings,
    /** Sends to the glasses; false when not connected. */
    private val sendToGlasses: (ByteArray) -> Boolean,
    private val log: (String) -> Unit,
    private val onState: (TranslateState) -> Unit,
    /** Called on the translator thread before the mic starts (stop the assistant: the glasses run one mic user). */
    private val beforeStart: () -> Unit,
) {
    private val worker = Executors.newSingleThreadScheduledExecutor { Thread(it, "translate") }
    private val player = PcmPlayer("translate-audio")
    private val decoder = MsbcDecoder()
    private var state = TranslateState()
    private var gemini: GeminiLive? = null
    /** Increases with each Gemini connection; callbacks of older connections are ignored. */
    private var generation = 0
    private var resumeHandle: String? = null
    private var reconnects = 0
    private var sessionSettings = AiSettings()
    private var lastPacket = 0L
    private var packets = 0L
    private var badFormat = -1
    private var watchdog: ScheduledFuture<*>? = null
    private var reconnectJob: ScheduledFuture<*>? = null
    private val heard = StringBuilder()
    private val said = StringBuilder()

    /** True while a session runs (read from other threads for routing). */
    @Volatile var active = false; private set

    fun start() = worker.execute {
        if (active) return@execute
        val s = settings()
        if (s.key.isBlank()) return@execute update { it.copy(error = "No Gemini API key. Set it in Gemini settings.") }
        beforeStart()
        // The official app ends AIVS before each start (TranslateHelper.java:136).
        if (!sendToGlasses(GlassesCommands.aivsStopCapture())) return@execute update { it.copy(error = "Glasses not connected") }
        active = true
        sessionSettings = s
        resumeHandle = null; reconnects = 0; packets = 0; badFormat = -1
        heard.clear(); said.clear(); decoder.reset()
        lastPacket = System.currentTimeMillis()
        log("Translate: start → ${s.translateTo} (${s.live})")
        update { TranslateState(TranslateState.Phase.Starting, s.translateTo) }
        connect()
        sendToGlasses(GlassesCommands.translateRecord(true))
        watchdog = worker.scheduleWithFixedDelay(::checkStream, STALL_S, 1, TimeUnit.SECONDS)
    }

    fun stop() = worker.execute { stopNow(null) }

    /** Voice-channel packet with b1 0x43/0x44 ([RecordAudio]); called on the session thread. */
    fun onRecordAudio(data: ByteArray) {
        if (!active) return
        worker.execute {
            if (!active) return@execute
            val chunk = RecordAudio.parse(data) ?: return@execute
            lastPacket = System.currentTimeMillis()
            if (++packets == 1L) log("Translate: mic stream started (format ${chunk.format})")
            val pcm = when (chunk.format) {
                RecordAudio.FORMAT_MSBC -> decoder.decode(chunk.audio)
                RecordAudio.FORMAT_PCM -> chunk.audio
                else -> {
                    if (badFormat != chunk.format) { badFormat = chunk.format; log("Translate: audio format ${chunk.format} not supported; dropped") }
                    return@execute
                }
            }
            if (pcm.isNotEmpty()) gemini?.sendAudio(pcm)
        }
    }

    /** RecordResponse while starting: a non-zero code means the glasses refused the mic. */
    fun onRecordResponse(code: Long, reason: String?) = worker.execute {
        if (!active || code == 0L || packets > 0) return@execute
        stopNow(reason ?: "Glasses refused to start the microphone (code $code)", sendStop = false)
    }

    /** Link to the glasses lost. */
    fun onDisconnected() = worker.execute {
        if (active) stopNow("Glasses disconnected", sendStop = false)
    }

    fun close() = worker.execute {
        stopNow(null)
        player.shutdown(); worker.shutdown()
    }

    private fun connect() {
        val s = sessionSettings
        val gen = ++generation
        val config = GeminiLive.Config(tools = false, interruptible = false, silenceMs = SILENCE_MS,
            compression = true, resumption = true, resumeHandle = resumeHandle)
        gemini = GeminiLive(s.key, s.live, s.voice, TranslatorPrompt.build(s.translateTo), Callbacks(gen), config).also { it.connect() }
    }

    private fun reconnect(why: String) {
        gemini?.close(); gemini = null
        if (++reconnects > MAX_RECONNECTS) return stopNow("Gemini connection lost: $why")
        log("Translate: reconnecting ($why, try $reconnects, resume=${resumeHandle != null})")
        update { it.copy(phase = TranslateState.Phase.Reconnecting) }
        reconnectJob?.cancel(false)
        // First retry at once (goAway); later ones back off.
        reconnectJob = worker.schedule({ if (active && gemini == null) connect() }, (reconnects - 1) * 1000L, TimeUnit.MILLISECONDS)
    }

    private fun checkStream() {
        if (!active) return
        val idle = System.currentTimeMillis() - lastPacket
        if (idle < STALL_S * 1000) return
        log("Translate: no mic audio for ${idle / 1000}s ($packets packets)")
        stopNow(if (packets == 0L) "The glasses sent no audio" else "The glasses stopped the microphone")
    }

    private fun stopNow(error: String?, sendStop: Boolean = true) {
        if (!active) return
        active = false
        watchdog?.cancel(false); reconnectJob?.cancel(false)
        if (sendStop) sendToGlasses(GlassesCommands.translateRecord(false))
        generation++
        gemini?.close(); gemini = null
        player.stop()
        commitLine()
        log("Translate: stopped after $packets packets" + (error?.let { ": $it" } ?: ""))
        update { it.copy(phase = TranslateState.Phase.Idle, current = null, error = error) }
    }

    private fun commitLine() {
        val line = TranslateState.Line(heard.toString().trim(), said.toString().trim())
        heard.clear(); said.clear()
        if (line.heard.isEmpty() && line.translation.isEmpty()) return
        if (line.translation.isNotEmpty()) log("Translate: ${line.heard} → ${line.translation}")
        update { it.copy(lines = (it.lines + line).takeLast(MAX_LINES), current = null) }
    }

    private fun publishCurrent() = update { it.copy(current = TranslateState.Line(heard.toString().trim(), said.toString().trim())) }

    private fun update(f: (TranslateState) -> TranslateState) { state = f(state); onState(state) }

    private inner class Callbacks(private val gen: Int) : GeminiLive.Listener {
        private fun run(block: () -> Unit) = worker.execute { if (active && gen == generation) block() }

        override fun onReady() = run {
            log("Translate: Gemini ready")
            update { it.copy(phase = TranslateState.Phase.Running, error = null) }
        }
        override fun onAudio(pcm: ByteArray, sampleRate: Int) = run { player.write(pcm, sampleRate) }
        override fun onInputText(text: String) = run { heard.append(text); publishCurrent() }
        override fun onOutputText(text: String) = run { said.append(text); publishCurrent() }
        override fun onInterrupted() = Unit // NO_INTERRUPTION: should not come; keep playing.
        override fun onTurnComplete() = run { reconnects = 0; commitLine() }
        override fun onToolCall(id: String, name: String, args: JSONObject) = run {
            gemini?.sendToolResponse(id, name, JSONObject().put("error", "No tools in translation mode"))
        }
        override fun onResumption(handle: String) = run { resumeHandle = handle }
        override fun onGoAway(info: String) = run { reconnect("server goAway $info") }
        override fun onClosed(reason: String) = run { reconnect(reason) }
    }

    companion object {
        const val MAX_LINES = 50
        /** No mic packet for this long while active = the glasses stopped the stream (~33 packets/s normally). */
        const val STALL_S = 6L
        const val MAX_RECONNECTS = 4
        /** Shorter end-of-speech silence than the default, so each sentence is translated sooner. */
        const val SILENCE_MS = 500
    }
}
