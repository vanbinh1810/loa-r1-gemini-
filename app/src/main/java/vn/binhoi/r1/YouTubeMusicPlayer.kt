package vn.binhoi.r1

import android.content.Context
import android.media.AudioManager
import android.media.MediaPlayer
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class TrackItem(
    val videoId: String,
    val title: String,
    val author: String,
    val durationSec: Int
)

class YouTubeMusicPlayer(private val context: Context) {
    private val pipedInstances = listOf(
        "https://pipedapi.kavin.rocks",
        "https://pipedapi.adminforge.de",
        "https://api.piped.private.coffee",
        "https://pipedapi.leptons.xyz"
    )
    private val invidiousInstances = listOf(
        "https://inv.nadeko.net",
        "https://invidious.nerdvpn.de",
        "https://yt.artemislena.eu"
    )

    private var mediaPlayer: MediaPlayer? = null
    @Volatile var currentTitle: String = "Không có nhạc"
    @Volatile var currentAuthor: String = ""
    @Volatile var isPlaying: Boolean = false
    private var pausedForTts: Boolean = false

    private fun httpGet(urlStr: String, timeoutMs: Int = 7000): String? {
        return try {
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                setRequestProperty("User-Agent", "Mozilla/5.0")
            }
            if (conn.responseCode !in 200..299) return null
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (_: Exception) {
            null
        }
    }

    fun search(query: String, limit: Int = 6): List<TrackItem> {
        val q = URLEncoder.encode(query.trim(), "UTF-8")
        // Try Piped instances first
        for (base in pipedInstances) {
            val body = httpGet("$base/search?q=$q&filter=music_songs") ?: continue
            try {
                val items = JSONObject(body).optJSONArray("items") ?: continue
                val results = mutableListOf<TrackItem>()
                for (i in 0 until minOf(items.length(), limit)) {
                    val o = items.getJSONObject(i)
                    val rawUrl = o.optString("url", "")
                    val vid = rawUrl.substringAfter("v=").substringBefore("&")
                    if (vid.isNotBlank()) {
                        results.add(
                            TrackItem(
                                videoId = vid,
                                title = o.optString("title", "Không rõ tên"),
                                author = o.optString("uploaderName", ""),
                                durationSec = o.optInt("duration", 0)
                            )
                        )
                    }
                }
                if (results.isNotEmpty()) return results
            } catch (_: Exception) {
            }
        }
        // Fallback to Invidious instances
        for (base in invidiousInstances) {
            val body = httpGet("$base/api/v1/search?q=$q&type=video") ?: continue
            try {
                val arr = JSONArray(body)
                val results = mutableListOf<TrackItem>()
                for (i in 0 until minOf(arr.length(), limit)) {
                    val o = arr.getJSONObject(i)
                    val vid = o.optString("videoId", "")
                    if (vid.isNotBlank()) {
                        results.add(
                            TrackItem(
                                videoId = vid,
                                title = o.optString("title", "Không rõ tên"),
                                author = o.optString("author", ""),
                                durationSec = o.optInt("lengthSeconds", 0)
                            )
                        )
                    }
                }
                if (results.isNotEmpty()) return results
            } catch (_: Exception) {
            }
        }
        return emptyList()
    }

    private fun resolveAudioUrl(videoId: String): String? {
        for (base in pipedInstances) {
            val body = httpGet("$base/streams/$videoId", 8000) ?: continue
            try {
                val streams = JSONObject(body).optJSONArray("audioStreams") ?: continue
                var bestUrl: String? = null
                for (i in 0 until streams.length()) {
                    val s = streams.getJSONObject(i)
                    val mime = s.optString("mimeType", "")
                    val url = s.optString("url", "")
                    if (url.isNotBlank() && mime.contains("audio/mp4")) return url
                    if (url.isNotBlank() && bestUrl == null) bestUrl = url
                }
                if (bestUrl != null) return bestUrl
            } catch (_: Exception) {
            }
        }
        for (base in invidiousInstances) {
            val body = httpGet("$base/api/v1/videos/$videoId", 8000) ?: continue
            try {
                val formats = JSONObject(body).optJSONArray("adaptiveFormats") ?: continue
                for (i in 0 until formats.length()) {
                    val f = formats.getJSONObject(i)
                    val type = f.optString("type", "")
                    val url = f.optString("url", "")
                    if (url.isNotBlank() && type.startsWith("audio/mp4")) return url
                }
            } catch (_: Exception) {
            }
        }
        return null
    }

    fun searchAndPlay(query: String): String {
        val list = search(query, 3)
        if (list.isEmpty()) return "Không tìm thấy bài hát '$query' trên YouTube lúc này."
        val first = list[0]
        return playById(first.videoId, first.title, first.author)
    }

    @Synchronized
    fun playById(videoId: String, title: String, author: String = ""): String {
        val audioUrl = resolveAudioUrl(videoId)
            ?: return "Không lấy được luồng nhạc YouTube cho bài $title, bạn thử lại sau ít giây."
        stop()
        return try {
            val mp = MediaPlayer()
            @Suppress("DEPRECATION")
            mp.setAudioStreamType(AudioManager.STREAM_MUSIC)
            mp.setDataSource(audioUrl)
            mp.setOnCompletionListener {
                isPlaying = false
                currentTitle = "Không có nhạc"
                currentAuthor = ""
            }
            mp.setOnErrorListener { _, _, _ ->
                isPlaying = false
                true
            }
            mp.prepare()
            mp.start()
            mediaPlayer = mp
            currentTitle = title
            currentAuthor = author
            isPlaying = true
            "Đang phát bài $title."
        } catch (e: Exception) {
            "Lỗi phát nhạc: ${e.message}"
        }
    }

    @Synchronized
    fun pause(): String {
        val mp = mediaPlayer ?: return "Hiện không có nhạc đang phát."
        if (mp.isPlaying) {
            mp.pause()
            isPlaying = false
            return "Đã tạm dừng nhạc."
        }
        return "Nhạc đang tạm dừng rồi."
    }

    @Synchronized
    fun resume(): String {
        val mp = mediaPlayer ?: return "Chưa có bài nhạc nào để phát tiếp."
        if (!mp.isPlaying) {
            mp.start()
            isPlaying = true
            return "Đã phát tiếp nhạc."
        }
        return "Nhạc vẫn đang phát."
    }

    @Synchronized
    fun stop(): String {
        try {
            mediaPlayer?.stop()
            mediaPlayer?.release()
        } catch (_: Exception) {
        }
        mediaPlayer = null
        isPlaying = false
        currentTitle = "Không có nhạc"
        currentAuthor = ""
        return "Đã tắt nhạc."
    }

    @Synchronized
    fun duckForTts() {
        val mp = mediaPlayer ?: return
        if (mp.isPlaying) {
            mp.pause()
            pausedForTts = true
        }
    }

    @Synchronized
    fun restoreAfterTts() {
        if (pausedForTts) {
            pausedForTts = false
            try {
                mediaPlayer?.start()
                isPlaying = true
            } catch (_: Exception) {
            }
        }
    }

    fun setVolumePercent(percent: Int): String {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val pct = percent.coerceIn(0, 100)
        val target = ((pct * max) / 100.0).toInt().coerceIn(0, max)
        am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
        return "Đã chỉnh âm lượng loa lên $pct phần trăm."
    }

    fun getVolumePercent(): Int {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        return (cur * 100) / max
    }

    fun adjustVolume(deltaPercent: Int): String = setVolumePercent(getVolumePercent() + deltaPercent)
}
