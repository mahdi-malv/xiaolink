package wtf.mahdi.glassesconnect.ai

import android.util.Base64
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Gemini Live API session over WebSocket (ai.google.dev/api/live).
 * Input: 16 kHz s16le PCM. Output: PCM chunks with the rate from inlineData.mimeType (24 kHz by default).
 * Server voice activity detection decides when the user stops speaking.
 * Tools: [TOOL_TAKE_PHOTO] {question}, [TOOL_CAPTURE_PHOTO] {}. The client answers the toolCall with [sendToolResponse] (text only: the session
 * never holds images, so answers cannot come from an older photo).
 */
class GeminiLive(
    private val apiKey: String,
    private val model: String,
    /** Prebuilt voice name; blank = model default. */
    private val voice: String,
    private val systemPrompt: String,
    private val listener: Listener,
    private val config: Config = Config(),
) {
    /** Session options; the defaults are the assistant's (tools, barge-in, no resumption). */
    data class Config(
        /** Declare take_photo / capture_photo. */
        val tools: Boolean = true,
        /** false = activityHandling NO_INTERRUPTION: new speech does not cut the current answer. */
        val interruptible: Boolean = true,
        /** Server VAD end-of-speech silence; null = server default. */
        val silenceMs: Int? = null,
        /** Sliding-window context compression, so long audio sessions do not hit the context limit. */
        val compression: Boolean = false,
        /** Ask for session resumption handles ([Listener.onResumption]); a non-blank value resumes that session. */
        val resumption: Boolean = false,
        val resumeHandle: String? = null,
    )

    interface Listener {
        fun onReady()
        fun onAudio(pcm: ByteArray, sampleRate: Int)
        fun onInputText(text: String)
        fun onOutputText(text: String)
        fun onInterrupted()
        fun onTurnComplete()
        fun onToolCall(id: String, name: String, args: JSONObject)
        fun onClosed(reason: String)
        /** Server will close soon (goAway {timeLeft}). The socket's own close follows later. */
        fun onGoAway(info: String) = onClosed("server goAway: $info")
        /** sessionResumptionUpdate with a resumable handle. */
        fun onResumption(handle: String) {}
    }

    private val client = OkHttpClient.Builder().pingInterval(20, TimeUnit.SECONDS).build()
    @Volatile private var socket: WebSocket? = null
    private val pending = ArrayList<String>()
    @Volatile var ready = false; private set
    @Volatile var open = false; private set

    fun connect() {
        val url = "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=$apiKey"
        open = true
        socket = client.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send(setupMessage().toString())
            }
            override fun onMessage(webSocket: WebSocket, text: String) = handle(text)
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) = handle(bytes.utf8())
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null); closed("closed $code ${reason.ifEmpty { "" }}".trim())
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) =
                closed("failure: ${t.message}" + (response?.let { " (HTTP ${it.code})" } ?: ""))
        })
    }

    fun sendAudio(pcm: ByteArray) = send(JSONObject().put("realtimeInput", JSONObject().put("audio",
        JSONObject().put("data", Base64.encodeToString(pcm, Base64.NO_WRAP)).put("mimeType", "audio/pcm;rate=16000"))).toString())

    /** Sends one live video frame (JPEG). Drops immediately when [!ready] so stale frames never queue. */
    fun sendVideo(jpeg: ByteArray): Boolean {
        if (!ready) return false
        return socket?.send(videoMessage(jpeg)) == true
    }

    /** Sends a typed user message as a completed turn. */
    fun sendText(text: String) {
        send(textMessage(text))
    }

    fun sendToolResponse(id: String, name: String, response: JSONObject) = send(JSONObject().put("toolResponse",
        JSONObject().put("functionResponses", JSONArray().put(JSONObject().put("id", id).put("name", name).put("response", response)))).toString())

    /** Tells the server the microphone is off so it can finish the turn. */
    fun endAudio() = send(JSONObject().put("realtimeInput", JSONObject().put("audioStreamEnd", true)).toString())

    fun close() {
        socket?.close(1000, "bye"); socket = null
        ready = false; open = false
    }

    private fun send(message: String) = synchronized(pending) {
        if (ready) socket?.send(message) else pending.add(message)
    }

    private fun setupMessage() = JSONObject().put("setup", JSONObject()
        .put("model", "models/$model")
        .put("generationConfig", JSONObject().put("responseModalities", JSONArray().put("AUDIO")).apply {
            if (voice.isNotBlank()) put("speechConfig", JSONObject().put("voiceConfig",
                JSONObject().put("prebuiltVoiceConfig", JSONObject().put("voiceName", voice))))
        })
        .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt))))
        .apply {
            if (!config.interruptible || config.silenceMs != null) put("realtimeInputConfig", JSONObject().apply {
                if (!config.interruptible) put("activityHandling", "NO_INTERRUPTION")
                config.silenceMs?.let { put("automaticActivityDetection", JSONObject().put("silenceDurationMs", it)) }
            })
            if (config.compression) put("contextWindowCompression", JSONObject().put("slidingWindow", JSONObject()))
            if (config.resumption) put("sessionResumption", JSONObject().apply {
                config.resumeHandle?.takeIf { it.isNotBlank() }?.let { put("handle", it) }
            })
            if (config.tools) put("tools", toolDeclarations())
        }
        .put("inputAudioTranscription", JSONObject())
        .put("outputAudioTranscription", JSONObject()))

    private fun toolDeclarations() = JSONArray().put(JSONObject().put("functionDeclarations", JSONArray().put(JSONObject()
            .put("name", TOOL_TAKE_PHOTO)
            .put("description", "Takes a new photo with the camera on the user's glasses, from the user's point of view, " +
                "and answers a question about it. Call it every time the question needs to see what the user is looking at now. " +
                "The photo is not kept; to save a picture, use $TOOL_CAPTURE_PHOTO.")
            .put("parameters", JSONObject().put("type", "OBJECT")
                .put("properties", JSONObject().put("question", JSONObject().put("type", "STRING")
                    .put("description", "The user's question about the photo, with any context needed to answer it.")))
                .put("required", JSONArray().put("question")))).put(JSONObject()
            .put("name", TOOL_CAPTURE_PHOTO)
            .put("description", "Takes a full-resolution photo with the glasses camera and saves it to the user's gallery, " +
                "like the camera button on the glasses. Call it when the user asks to take, snap or save a picture or photo."))))

    private fun handle(text: String) {
        val msg = runCatching { JSONObject(text) }.getOrElse { return }
        if (msg.has("setupComplete")) {
            synchronized(pending) { ready = true; pending.forEach { socket?.send(it) }; pending.clear() }
            listener.onReady()
        }
        msg.optJSONObject("goAway")?.let { listener.onGoAway(it.toString()) }
        msg.optJSONObject("sessionResumptionUpdate")?.let { u ->
            u.optString("newHandle").takeIf { u.optBoolean("resumable") && it.isNotEmpty() }?.let(listener::onResumption)
        }
        msg.optJSONObject("toolCall")?.optJSONArray("functionCalls")?.let { calls ->
            for (i in 0 until calls.length()) calls.optJSONObject(i)?.let { listener.onToolCall(it.optString("id"), it.optString("name"), it.optJSONObject("args") ?: JSONObject()) }
        }
        val content = msg.optJSONObject("serverContent") ?: return
        content.optJSONObject("inputTranscription")?.optString("text")?.takeIf { it.isNotEmpty() }?.let(listener::onInputText)
        content.optJSONObject("outputTranscription")?.optString("text")?.takeIf { it.isNotEmpty() }?.let(listener::onOutputText)
        content.optJSONObject("modelTurn")?.optJSONArray("parts")?.let { parts ->
            for (i in 0 until parts.length()) {
                val inline = parts.optJSONObject(i)?.optJSONObject("inlineData") ?: continue
                val mime = inline.optString("mimeType")
                if (!mime.startsWith("audio/pcm")) continue
                val rate = Regex("rate=(\\d+)").find(mime)?.groupValues?.get(1)?.toIntOrNull() ?: 24000
                listener.onAudio(Base64.decode(inline.optString("data"), Base64.DEFAULT), rate)
            }
        }
        if (content.optBoolean("interrupted")) listener.onInterrupted()
        if (content.optBoolean("turnComplete")) listener.onTurnComplete()
    }

    companion object {
        const val TOOL_TAKE_PHOTO = "take_photo"
        const val TOOL_CAPTURE_PHOTO = "capture_photo"

        internal fun videoMessage(jpeg: ByteArray): String {
            val b64 = ByteString.of(*jpeg).base64()
            return """{"realtimeInput":{"video":{"mimeType":"image/jpeg","data":"$b64"}}}"""
        }

        internal fun textMessage(text: String): String =
            """{"clientContent":{"turns":[{"role":"user","parts":[{"text":${jsonQuote(text)}}]}],"turnComplete":true}}"""

        private fun jsonQuote(s: String): String = buildString(s.length + 2) {
            append('"')
            for (ch in s) {
                when (ch) {
                    '"' -> append("\\\"")
                    '\\' -> append("\\\\")
                    '\b' -> append("\\b")
                    '\u000C' -> append("\\f")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> if (ch.code < 0x20) append("\\u%04x".format(ch.code)) else append(ch)
                }
            }
            append('"')
        }
    }

    private fun closed(reason: String) {
        if (!open) return
        ready = false; open = false
        listener.onClosed(reason)
    }
}
