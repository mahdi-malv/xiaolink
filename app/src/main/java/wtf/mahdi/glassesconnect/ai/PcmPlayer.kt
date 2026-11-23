package wtf.mahdi.glassesconnect.ai

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import java.util.concurrent.Executors

/**
 * Streams mono s16le PCM chunks as media on its own thread. Media goes to A2DP, so it plays in the glasses while
 * they are connected (analysis/commands.md, AIVS section). All calls are queued in order.
 */
class PcmPlayer(threadName: String) {
    private val thread = Executors.newSingleThreadExecutor { Thread(it, threadName) }
    private var track: AudioTrack? = null
    private var trackRate = 0
    private var framesWritten = 0L

    fun write(pcm: ByteArray, rate: Int) = thread.execute { play(pcm, rate) }

    /** Runs [then] (on the player thread) after the queued audio has played, at most 30 s later. */
    fun drain(then: () -> Unit) = thread.execute { drainNow(); then() }

    /** Drops queued audio and releases the track. */
    fun stop() = thread.execute {
        track?.let { it.pause(); it.flush(); it.release() }
        track = null; trackRate = 0; framesWritten = 0
    }

    fun shutdown() { stop(); thread.shutdown() }

    private fun play(pcm: ByteArray, rate: Int) {
        if (track == null || trackRate != rate) {
            track?.release()
            val min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            track = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setBufferSizeInBytes(maxOf(min, rate / 2))
                .setTransferMode(AudioTrack.MODE_STREAM).build()
                .also { it.play() }
            trackRate = rate; framesWritten = 0
        }
        track?.write(pcm, 0, pcm.size)
        framesWritten += pcm.size / 2
    }

    private fun drainNow() {
        val t = track ?: return
        val end = System.currentTimeMillis() + 30_000
        while (System.currentTimeMillis() < end && (t.playbackHeadPosition.toLong() and 0xffffffffL) < framesWritten) Thread.sleep(50)
    }
}
