package wtf.mahdi.glassesconnect.ai

import okio.ByteString.Companion.decodeBase64
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiLiveVideoTest {
    @Test fun videoMessageEncodesJpegBase64() {
        val jpeg = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte(), 0xe0.toByte(), 1, 2, 3, 4)
        val msg = GeminiLive.videoMessage(jpeg)
        assertTrue(msg, msg.contains("\"realtimeInput\""))
        assertTrue(msg, msg.contains("\"mimeType\":\"image/jpeg\""))
        val dataMatch = Regex("\"data\":\"([^\"]+)\"").find(msg)
        assertNotNull("missing base64 data in $msg", dataMatch)
        val decoded = dataMatch!!.groupValues[1].decodeBase64()?.toByteArray()
        assertNotNull(decoded)
        assertArrayEquals(jpeg, decoded)
    }

    @Test fun textMessageFormatsUserTurnAndEscapesSpecialChars() {
        val msg = GeminiLive.textMessage("What's \"that\"?\nLine 2\\end")
        assertTrue(msg, msg.contains("\"clientContent\""))
        assertTrue(msg, msg.contains("\"role\":\"user\""))
        assertTrue(msg, msg.contains("\"turnComplete\":true"))
        assertEquals(
            """{"clientContent":{"turns":[{"role":"user","parts":[{"text":"What's \"that\"?\nLine 2\\end"}]}],"turnComplete":true}}""",
            msg,
        )
    }

    @Test fun sendVideoDropsFramesWhenNotReady() {
        val dummyListener = object : GeminiLive.Listener {
            override fun onReady() = Unit
            override fun onAudio(pcm: ByteArray, sampleRate: Int) = Unit
            override fun onInputText(text: String) = Unit
            override fun onOutputText(text: String) = Unit
            override fun onInterrupted() = Unit
            override fun onTurnComplete() = Unit
            override fun onToolCall(id: String, name: String, args: JSONObject) = Unit
            override fun onClosed(reason: String) = Unit
        }
        val live = GeminiLive("key", "gemini-4-live", "", "prompt", dummyListener)
        assertFalse(live.ready)
        assertFalse(live.sendVideo(byteArrayOf(0xff.toByte(), 0xd8.toByte())))
        // Confirm nothing was queued into pending (check via reflection).
        val pendingField = GeminiLive::class.java.getDeclaredField("pending").apply { isAccessible = true }
        val pending = pendingField.get(live) as List<*>
        assertTrue("sendVideo must not buffer in pending when !ready", pending.isEmpty())
    }
}
