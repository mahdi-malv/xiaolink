package wtf.mahdi.glassesconnect.ai

import android.media.AudioManager
import org.json.JSONObject
import wtf.mahdi.glassesconnect.protocol.GlassesCommands
import wtf.mahdi.glassesconnect.protocol.GlassesEvents
import wtf.mahdi.glassesconnect.stream.AacDecoder
import wtf.mahdi.glassesconnect.stream.Flv
import wtf.mahdi.glassesconnect.stream.FrameSampler
import wtf.mahdi.glassesconnect.stream.LivePreview
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/** Live multimodal video chat state for the UI. */
data class VideoChatState(
    val phase: Phase = Phase.Idle,
    val speaking: Boolean = false,
    val muted: Boolean = false,
    val echoGate: Boolean = true,
    /** Phone speaker by default: O95 firmware mutes glasses A2DP speakers while RTMP live streaming is active. */
    val output: PcmPlayer.Output = PcmPlayer.Output.PhoneSpeaker,
    val framesSent: Int = 0,
    val audioPackets: Long = 0,
    val lines: List<Line> = emptyList(),
    val current: Line? = null,
    val error: String? = null,
) {
    enum class Phase { Idle, Starting, WaitingVideo, Live, Reconnecting }
    data class Line(val heard: String, val answer: String, val typed: Boolean = false)
    val active get() = phase != Phase.Idle
}

/** System prompt for [LiveVideoChat]. */
object VideoChatPrompt {
    const val SYSTEM_PROMPT = "You are a helpful voice assistant running on smart glasses with a live first-person camera feed " +
        "(about one frame per second). The wearer hears you through speakers, so answer briefly, naturally, and " +
        "conversationally in the language the user speaks. Never use markdown, bullet points, or numbered lists. " +
        "Describe what is currently visible in the latest frames directly without asking the user to take a photo. " +
        "Ignore brief background noise or unintelligible sounds."
}

/**
 * Live multimodal video chat: glasses RTMP push (480p @ 15 fps H.264 + 48 kHz stereo AAC) → phone [LivePreview] tap →
 * off-screen [FrameSampler] (1 FPS JPEG) + [AacDecoder] (16 kHz mono PCM) → [GeminiLive] → 24 kHz PCM playback.
 * Device-verified 2026-12-05: O95 firmware hardware-mutes glasses A2DP speakers during RTMP live streaming and drops
 * RTMP on HFP SCO, so playback defaults to [PcmPlayer.Output.PhoneSpeaker].
 */
class LiveVideoChat(
    private val settings: () -> AiSettings,
    private val preview: LivePreview,
    private val audioManager: AudioManager?,
    /** Sends a WearPacket to the glasses; false when not connected. */
    private val sendToGlasses: (ByteArray) -> Boolean,
    private val log: (String) -> Unit,
    private val onState: (VideoChatState) -> Unit,
    /** Called on the video-chat thread before starting (stops AiAssistant and LiveTranslator). */
    private val beforeStart: () -> Unit,
) {
    private val worker = Executors.newSingleThreadScheduledExecutor { Thread(it, "video-chat") }
    private val player = PcmPlayer("video-chat-audio", audioManager, log)

    private var state = VideoChatState()
    private var gemini: GeminiLive? = null
    private var sampler: FrameSampler? = null
    private var aac: AacDecoder? = null
    private var sessionSettings = AiSettings()
    /** Increments on each Gemini connection or stop; callbacks from older connections are ignored. */
    private var generation = 0
    /** Increments whenever playback starts or is interrupted so stale drain callbacks do not unmute early. */
    private var speakingTurn = 0
    private var speakingGateUntil = 0L
    private var resumeHandle: String? = null
    private var reconnects = 0
    private var startedMs = 0L
    private var lastVideoMs = 0L
    private var videoReceived = false
    private var framesSentCount = 0
    private var audioPacketCount = 0L
    private var watchdog: ScheduledFuture<*>? = null
    private var reconnectJob: ScheduledFuture<*>? = null
    private val heard = StringBuilder()
    private val said = StringBuilder()
    private var currentTyped = false

    /** True while a video chat session is running (read from other threads for routing). */
    @Volatile var active = false; private set

    fun start(phoneIp: String) = worker.execute {
        if (active) return@execute
        val s = settings()
        if (s.key.isBlank()) return@execute update { it.copy(error = "No Gemini API key. Set it in Gemini settings.") }
        val ip = phoneIp.trim()
        if (ip.isBlank()) return@execute update { it.copy(error = "No phone IP address. Join Wi-Fi or enable hotspot.") }

        beforeStart()
        val url = "rtmp://$ip:${LivePreview.PORT}/live/xiaolink"
        val newSampler = FrameSampler(intervalMs = 1000L, log = log, onFrame = ::onSampledFrame)
        val newAac = AacDecoder(log = log, onPcm = ::onDecodedPcm)
        sampler = newSampler
        aac = newAac

        preview.setTap(object : LivePreview.Tap {
            override fun onPublish(client: String) = worker.execute {
                if (active) log("VideoChat: RTMP publisher connected ($client)")
            }
            override fun onVideoConfig(config: Flv.Config, width: Int, height: Int) {
                newSampler.onConfig(config, width, height)
            }
            override fun onVideoFrame(frame: Flv.Frame, timestamp: Long) {
                newSampler.onFrame(frame, timestamp)
            }
            override fun onAudio(tag: ByteArray, timestamp: Long) {
                newAac.feed(tag, timestamp)
            }
            override fun onDisconnect() = worker.execute {
                if (active) {
                    log("VideoChat: RTMP publisher disconnected")
                    newSampler.reset()
                    newAac.reset()
                }
            }
        })
        preview.start()

        // 480p @ 15 fps, Auto mode (lowest thermal/battery preset; device-verified 2026-10-16).
        if (!sendToGlasses(GlassesCommands.liveStart(url, resolution = 1, fps = 15, streamMode = 1))) {
            preview.setTap(null)
            newSampler.release(); sampler = null
            newAac.release(); aac = null
            preview.stop()
            return@execute update { it.copy(error = "Glasses not connected") }
        }

        active = true
        sessionSettings = s
        resumeHandle = null
        reconnects = 0
        startedMs = System.currentTimeMillis()
        lastVideoMs = 0L
        videoReceived = false
        framesSentCount = 0
        audioPacketCount = 0L
        speakingGateUntil = 0L
        heard.clear(); said.clear(); currentTyped = false

        log("VideoChat: start ($url, model=${s.live}, echoGate=${state.echoGate}, output=${state.output})")
        player.setOutput(state.output)
        update {
            it.copy(
                phase = VideoChatState.Phase.Starting,
                speaking = false,
                framesSent = 0,
                audioPackets = 0,
                current = null,
                error = null,
            )
        }
        connectGemini()
        watchdog = worker.scheduleWithFixedDelay(::checkStream, 1, 1, TimeUnit.SECONDS)
    }

    fun stop() = worker.execute { stopNow(null, sendStop = true) }

    fun sendText(text: String) = worker.execute {
        val clean = text.trim()
        if (!active || clean.isEmpty()) return@execute
        val g = gemini ?: return@execute
        if (!g.ready) return@execute
        if (said.isNotEmpty()) commitLine()
        if (heard.isNotEmpty()) heard.append(' ')
        heard.append(clean)
        currentTyped = true
        publishCurrent()
        log("VideoChat typed: $clean")
        g.sendText(clean)
    }

    fun toggleMute() = worker.execute {
        val next = !state.muted
        log("VideoChat: mic ${if (next) "muted" else "unmuted"}")
        update { it.copy(muted = next) }
    }

    fun setOutput(output: PcmPlayer.Output) = worker.execute {
        if (state.output == output) return@execute
        log("VideoChat: audio output -> $output")
        player.setOutput(output)
        update { it.copy(output = output) }
    }

    fun toggleEchoGate() = worker.execute {
        val next = !state.echoGate
        log("VideoChat: echo gate ${if (next) "ON" else "OFF (barge-in)"}")
        if (!next) speakingGateUntil = 0L
        update { it.copy(echoGate = next) }
        if (active && gemini != null) {
            gemini?.close(); gemini = null
            update { it.copy(phase = VideoChatState.Phase.Reconnecting) }
            connectGemini()
        }
    }

    /** Glasses LiveStatus (Interconnection 23/47) forwarded by GlassesController. */
    fun onLiveStatus(code: Long, summary: String) = worker.execute {
        if (!active) return@execute
        when (code) {
            1L -> log("VideoChat: glasses live confirmed")
            15L -> log("VideoChat: glasses RTMP reconnecting")
            2L -> stopNow("Glasses stopped streaming", sendStop = false)
            else -> {
                val reason = GlassesEvents.LIVE_CODES[code] ?: summary
                stopNow("Glasses live stream error: $reason (code $code)", sendStop = false)
            }
        }
    }

    fun onDisconnected() = worker.execute {
        if (active) stopNow("Glasses disconnected", sendStop = false)
    }

    fun close() = worker.execute {
        stopNow(null, sendStop = true)
        player.shutdown()
        worker.shutdown()
    }

    private fun onSampledFrame(jpeg: ByteArray) = worker.execute {
        if (!active) return@execute
        lastVideoMs = System.currentTimeMillis()
        if (!videoReceived) {
            videoReceived = true
            log("VideoChat: first video frame (${jpeg.size} B)")
        }
        val g = gemini
        if (g != null && g.ready && g.sendVideo(jpeg)) {
            framesSentCount++
            val nextPhase = if (state.phase == VideoChatState.Phase.WaitingVideo || state.phase == VideoChatState.Phase.Starting) {
                VideoChatState.Phase.Live
            } else {
                state.phase
            }
            update { it.copy(phase = nextPhase, framesSent = framesSentCount) }
        }
    }

    private fun onDecodedPcm(pcm: ByteArray) = worker.execute {
        if (!active) return@execute
        audioPacketCount++
        if (audioPacketCount == 1L) log("VideoChat: first audio pcm (${pcm.size} B)")
        if (audioPacketCount == 1L || audioPacketCount % 25L == 0L) {
            update { it.copy(audioPackets = audioPacketCount) }
        }
        if (state.muted) return@execute
        val now = System.currentTimeMillis()
        if (state.echoGate && speakingGateUntil > now) return@execute
        val g = gemini ?: return@execute
        if (g.ready) g.sendAudio(pcm)
    }

    private fun connectGemini() {
        val s = sessionSettings
        val gen = ++generation
        val config = GeminiLive.Config(
            tools = false,
            interruptible = !state.echoGate,
            compression = true,
            resumption = true,
            resumeHandle = resumeHandle,
        )
        val prompt = s.systemPrompt(VideoChatPrompt.SYSTEM_PROMPT)
        gemini = GeminiLive(s.key, s.live, s.voice, prompt, Callbacks(gen), config).also { it.connect() }
    }

    private fun reconnect(why: String) {
        gemini?.close(); gemini = null
        if (++reconnects > MAX_RECONNECTS) return stopNow("Gemini connection lost: $why", sendStop = true)
        log("VideoChat: reconnecting ($why, try $reconnects, resume=${resumeHandle != null})")
        update { it.copy(phase = VideoChatState.Phase.Reconnecting, speaking = false) }
        speakingGateUntil = 0L
        reconnectJob?.cancel(false)
        reconnectJob = worker.schedule({ if (active && gemini == null) connectGemini() }, (reconnects - 1) * 1000L, TimeUnit.MILLISECONDS)
    }

    private fun checkStream() {
        if (!active) return
        val now = System.currentTimeMillis()
        if (!videoReceived) {
            val waitS = (now - startedMs) / 1000L
            if (waitS >= CONNECT_TIMEOUT_S) {
                log("VideoChat: no video received after ${waitS}s")
                stopNow("No video from glasses after ${CONNECT_TIMEOUT_S}s. Check Glasses Wi-Fi and phone IP.", sendStop = true)
            }
        } else {
            val idleS = (now - lastVideoMs) / 1000L
            if (idleS >= STALL_S) {
                log("VideoChat: video stalled for ${idleS}s")
                stopNow("Video stream stalled", sendStop = true)
            }
        }
    }

    private fun stopNow(error: String?, sendStop: Boolean) {
        if (!active) return
        active = false
        watchdog?.cancel(false); watchdog = null
        reconnectJob?.cancel(false); reconnectJob = null
        if (sendStop) sendToGlasses(GlassesCommands.liveStop())
        preview.setTap(null)
        sampler?.release(); sampler = null
        aac?.release(); aac = null
        preview.stop()
        generation++
        speakingTurn++
        speakingGateUntil = 0L
        gemini?.close(); gemini = null
        player.stop()
        commitLine()
        log("VideoChat: stopped ($framesSentCount frames, $audioPacketCount audio pkts)" + (error?.let { ": $it" } ?: ""))
        update {
            it.copy(
                phase = VideoChatState.Phase.Idle,
                speaking = false,
                current = null,
                audioPackets = audioPacketCount,
                error = error,
            )
        }
    }

    private fun commitLine() {
        val line = VideoChatState.Line(heard.toString().trim(), said.toString().trim(), typed = currentTyped)
        heard.clear(); said.clear(); currentTyped = false
        if (line.heard.isEmpty() && line.answer.isEmpty()) return
        if (line.answer.isNotEmpty()) log("VideoChat: ${line.heard} → ${line.answer}")
        update { it.copy(lines = (it.lines + line).takeLast(MAX_LINES), current = null) }
    }

    private fun publishCurrent() = update {
        it.copy(current = VideoChatState.Line(heard.toString().trim(), said.toString().trim(), typed = currentTyped))
    }

    private fun update(f: (VideoChatState) -> VideoChatState) {
        state = f(state)
        onState(state)
    }

    private inner class Callbacks(private val gen: Int) : GeminiLive.Listener {
        private fun run(block: () -> Unit) = worker.execute { if (active && gen == generation) block() }

        override fun onReady() = run {
            log("VideoChat: Gemini ready")
            val next = if (videoReceived) VideoChatState.Phase.Live else VideoChatState.Phase.WaitingVideo
            update { it.copy(phase = next, error = null) }
        }

        override fun onAudio(pcm: ByteArray, sampleRate: Int) = run {
            speakingTurn++
            speakingGateUntil = Long.MAX_VALUE
            if (!state.speaking) update { it.copy(speaking = true) }
            player.write(pcm, sampleRate)
        }

        override fun onInputText(text: String) = run {
            heard.append(text)
            publishCurrent()
        }

        override fun onOutputText(text: String) = run {
            said.append(text)
            publishCurrent()
        }

        override fun onInterrupted() = run {
            log("VideoChat: interrupted")
            speakingTurn++
            speakingGateUntil = 0L
            player.stop()
            update { it.copy(speaking = false) }
            commitLine()
        }

        override fun onTurnComplete() = run {
            reconnects = 0
            commitLine()
            val turn = speakingTurn
            player.drain {
                worker.execute {
                    if (active && gen == generation && turn == speakingTurn) {
                        speakingGateUntil = System.currentTimeMillis() + ECHO_TAIL_MS
                        update { it.copy(speaking = false) }
                    }
                }
            }
        }

        override fun onToolCall(id: String, name: String, args: JSONObject) = run {
            gemini?.sendToolResponse(id, name, JSONObject().put("error", "No tools in live video chat"))
        }

        override fun onResumption(handle: String) = run { resumeHandle = handle }

        override fun onGoAway(info: String) = run { reconnect("server goAway $info") }

        override fun onClosed(reason: String) = run { reconnect(reason) }
    }

    companion object {
        const val MAX_LINES = 50
        const val CONNECT_TIMEOUT_S = 25L
        const val STALL_S = 10L
        const val MAX_RECONNECTS = 4
        const val ECHO_TAIL_MS = 350L
    }
}
