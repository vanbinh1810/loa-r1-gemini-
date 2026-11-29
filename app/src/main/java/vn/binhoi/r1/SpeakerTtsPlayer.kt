package vn.binhoi.r1

import android.content.Context
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.ToneGenerator
import android.speech.tts.TextToSpeech
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class SpeakerTtsPlayer(private val context: Context) {
    private var localTts: TextToSpeech? = null
    private var ttsReady = false

    init {
        localTts = TextToSpeech(context) { status ->
            if (status == TextToSpeech.SUCCESS) {
                localTts?.language = Locale("vi", "VN")
                ttsReady = true
            }
        }
    }

    fun playWakeBeep() {
        try {
            val tone = ToneGenerator(AudioManager.STREAM_MUSIC, 85)
            tone.startTone(ToneGenerator.TONE_PROP_BEEP, 180)
            Thread.sleep(220)
            tone.release()
        } catch (_: Exception) {
        }
    }

    fun speak(text: String) {
        val clean = text.replace(Regex("[*_#`]+"), " ").replace(Regex("\\s+"), " ").trim()
        if (clean.isEmpty()) return
        for (chunk in splitChunks(clean, 170)) {
            if (!playGoogleTtsChunk(chunk) && ttsReady) {
                @Suppress("DEPRECATION")
                localTts?.speak(chunk, TextToSpeech.QUEUE_ADD, null)
            }
        }
    }

    private fun splitChunks(text: String, maxLen: Int): List<String> {
        val out = mutableListOf<String>()
        var remaining = text
        while (remaining.length > maxLen) {
            var cut = remaining.lastIndexOf(' ', maxLen)
            if (cut <= 0) cut = maxLen
            out.add(remaining.substring(0, cut).trim())
            remaining = remaining.substring(cut).trim()
        }
        if (remaining.isNotEmpty()) out.add(remaining)
        return out
    }

    private fun playGoogleTtsChunk(chunk: String): Boolean {
        return try {
            val encoded = URLEncoder.encode(chunk, "UTF-8")
            val url = "https://translate.google.com/translate_tts?ie=UTF-8&client=tw-ob&tl=vi&q=$encoded"
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8000
                readTimeout = 8000
                setRequestProperty("User-Agent", "Mozilla/5.0")
            }
            if (conn.responseCode != 200) return false
            val tmpFile = File(context.cacheDir, "tts_reply.mp3")
            conn.inputStream.use { input -> tmpFile.outputStream().use { output -> input.copyTo(output) } }
            val latch = CountDownLatch(1)
            val mp = MediaPlayer()
            @Suppress("DEPRECATION")
            mp.setAudioStreamType(AudioManager.STREAM_MUSIC)
            mp.setDataSource(tmpFile.absolutePath)
            mp.setOnCompletionListener { latch.countDown() }
            mp.setOnErrorListener { _, _, _ -> latch.countDown(); true }
            mp.prepare()
            mp.start()
            latch.await(20, TimeUnit.SECONDS)
            mp.release()
            true
        } catch (_: Exception) {
            false
        }
    }

    fun release() {
        localTts?.stop()
        localTts?.shutdown()
    }
}
