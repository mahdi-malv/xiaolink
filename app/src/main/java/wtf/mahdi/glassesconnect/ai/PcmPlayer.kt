package wtf.mahdi.glassesconnect.ai

import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import java.util.concurrent.Executors

/**
 * Streams mono s16le PCM chunks as media on its own thread.
 * [Output.Default] uses the default media route (BT A2DP / glasses when connected).
 * [Output.PhoneSpeaker] forces the phone's built-in speaker via [AudioTrack.setPreferredDevice].
 * All calls are queued in order.
 */
class PcmPlayer(
    threadName: String,
    private val audioManager: AudioManager? = null,
    private val log: ((String) -> Unit)? = null,
) {
    enum class Output { Default, PhoneSpeaker }

    private val thread = Executors.newSingleThreadExecutor { Thread(it, threadName) }
    private var track: AudioTrack? = null
    private var trackRate = 0
    private var trackOutput = Output.Default
    private var desiredOutput = Output.Default
    private var framesWritten = 0L

    fun setOutput(output: Output) = thread.execute {
        if (desiredOutput == output) return@execute
        desiredOutput = output
        releaseTrack()
    }

    fun write(pcm: ByteArray, rate: Int) = thread.execute { play(pcm, rate) }

    /** Runs [then] (on the player thread) after the queued audio has played, at most 30 s later. */
    fun drain(then: () -> Unit) = thread.execute { drainNow(); then() }

    /** Drops queued audio and releases the track. */
    fun stop() = thread.execute { releaseTrack() }

    fun shutdown() { stop(); thread.shutdown() }

    private fun play(pcm: ByteArray, rate: Int) {
        if (track == null || trackRate != rate || trackOutput != desiredOutput) {
            releaseTrack()
            val out = desiredOutput
            val min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val t = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setBufferSizeInBytes(maxOf(min, rate / 2))
                .setTransferMode(AudioTrack.MODE_STREAM).build()

            when (out) {
                Output.PhoneSpeaker -> {
                    val speaker = audioManager?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                        ?.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                    if (speaker != null) {
                        val ok = t.setPreferredDevice(speaker)
                        log?.invoke("Audio: preferred PhoneSpeaker (${speaker.productName}) ok=$ok")
                    } else {
                        log?.invoke("Audio: built-in speaker not found")
                    }
                }
                Output.Default -> {
                    t.setPreferredDevice(null)
                    log?.invoke("Audio: default output (A2DP)")
                }
            }

            t.play()
            track = t
            trackRate = rate
            trackOutput = out
            framesWritten = 0
        }
        track?.write(pcm, 0, pcm.size)
        framesWritten += pcm.size / 2
    }

    private fun releaseTrack() {
        track?.let { runCatching { it.pause(); it.flush(); it.release() } }
        track = null; trackRate = 0; framesWritten = 0
    }

    private fun drainNow() {
        val t = track ?: return
        val end = System.currentTimeMillis() + 30_000
        while (System.currentTimeMillis() < end && (t.playbackHeadPosition.toLong() and 0xffffffffL) < framesWritten) Thread.sleep(50)
    }
}
