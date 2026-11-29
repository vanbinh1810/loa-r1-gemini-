package vn.binhoi.r1

import android.content.Context
import android.media.AudioManager
import android.media.MediaPlayer
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors

data class TrackItem(
    val videoId: String,
    val title: String,
    val author: String,
    val durationSec: Int
)

class YouTubeMusicPlayer(private val context: Context) {
    private val pipedInstances = listOf(
        "https://api.piped.private.coffee",
        "https://pipedapi.kavin.rocks",
        "https://pipedapi.adminforge.de"
    )
    private val invidiousInstances = listOf(
        "https://inv.nadeko.net",
        "https://invidious.nerdvpn.de",
        "https://yt.artemislena.eu"
    )

    private var mediaPlayer: MediaPlayer? = null
    private var proxySocket: ServerSocket? = null
    private val proxyPool = Executors.newCachedThreadPool()
    @Volatile private var proxyTargetUrl: String = ""
    @Volatile var currentTitle: String = "Không có nhạc"
    @Volatile var currentAuthor: String = ""
    @Volatile var isPlaying: Boolean = false
    @Volatile var lastError: String = ""
    private var pausedForTts: Boolean = false

    private fun startLocalAudioProxy(): Int {
        proxySocket?.let { if (!it.isClosed) return it.localPort }
        val ss = ServerSocket(0)
        proxySocket = ss
        val port = ss.localPort
        proxyPool.execute {
            while (!ss.isClosed) {
                try {
                    val client = ss.accept()
                    proxyPool.execute { relayStream(client) }
                } catch (_: Exception) {
                    break
                }
            }
        }
        return port
    }

    private fun relayStream(client: java.net.Socket) {
        try {
            client.soTimeout = 15000
            val reader = client.getInputStream().bufferedReader(Charsets.ISO_8859_1)
            var rangeHeader: String? = null
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                if (line.lowercase().startsWith("range:")) rangeHeader = line.substringAfter(":").trim()
            }
            val target = proxyTargetUrl
            if (target.isBlank()) { client.close(); return }
            val conn = (URL(target).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10000
                readTimeout = 20000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "com.google.ios.youtube/19.29.1 (iPhone16,2; U; CPU iOS 17_5_1 like Mac OS X;)")
                if (rangeHeader != null) setRequestProperty("Range", rangeHeader)
            }
            val code = conn.responseCode
            val contentType = conn.contentType ?: "audio/mp4"
            val contentLen = conn.contentLengthLong
            val contentRange = conn.getHeaderField("Content-Range")
            val sb = StringBuilder("HTTP/1.1 $code OK\r\nContent-Type: $contentType\r\nAccept-Ranges: bytes\r\n")
            if (contentLen > 0) sb.append("Content-Length: $contentLen\r\n")
            if (!contentRange.isNullOrBlank()) sb.append("Content-Range: $contentRange\r\n")
            sb.append("Connection: close\r\n\r\n")

            val out = client.getOutputStream()
            out.write(sb.toString().toByteArray(Charsets.US_ASCII))
            conn.inputStream.use { inp ->
                val buf = ByteArray(16384)
                while (true) {
                    val n = inp.read(buf)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                }
            }
            out.flush()
        } catch (_: Exception) {
        } finally {
            try { client.close() } catch (_: Exception) {}
        }
    }

    private fun httpGet(urlStr: String, timeoutMs: Int = 8000): String? {
        return try {
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
            }
            if (conn.responseCode !in 200..299) {
                lastError = "HTTP ${conn.responseCode} from $urlStr"
                return null
            }
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (e: Exception) {
            lastError = "${e.javaClass.simpleName}: ${e.message}"
            null
        }
    }

    private fun httpPostJson(urlStr: String, body: String, userAgent: String, timeoutMs: Int = 9000): String? {
        return try {
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("User-Agent", userAgent)
                doOutput = true
                OutputStreamWriter(outputStream, Charsets.UTF_8).use { it.write(body) }
            }
            if (conn.responseCode !in 200..299) {
                lastError = "HTTP ${conn.responseCode} from $urlStr"
                return null
            }
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (e: Exception) {
            lastError = "${e.javaClass.simpleName}: ${e.message}"
            null
        }
    }

    fun search(query: String, limit: Int = 8): List<TrackItem> {
        lastError = ""
        val ytRes = searchYouTubeInnerTube(query, limit)
        if (ytRes.isNotEmpty()) return ytRes

        val q = URLEncoder.encode(query.trim(), "UTF-8")
        for (base in invidiousInstances) {
            val body = httpGet("$base/api/v1/search?q=$q&type=video") ?: continue
            try {
                val arr = JSONArray(body)
                val results = mutableListOf<TrackItem>()
                for (i in 0 until minOf(arr.length(), limit)) {
                    val o = arr.getJSONObject(i)
                    val vid = o.optString("videoId", "")
                    if (vid.isNotBlank()) {
                        results.add(TrackItem(vid, o.optString("title", "Không rõ"), o.optString("author", ""), o.optInt("lengthSeconds", 0)))
                    }
                }
                if (results.isNotEmpty()) return results
            } catch (_: Exception) {}
        }
        for (base in pipedInstances) {
            val body = httpGet("$base/search?q=$q&filter=music_songs") ?: continue
            try {
                val items = JSONObject(body).optJSONArray("items") ?: continue
                val results = mutableListOf<TrackItem>()
                for (i in 0 until minOf(items.length(), limit)) {
                    val o = items.getJSONObject(i)
                    val vid = o.optString("url", "").substringAfter("v=").substringBefore("&")
                    if (vid.isNotBlank()) {
                        results.add(TrackItem(vid, o.optString("title", "Không rõ"), o.optString("uploaderName", ""), o.optInt("duration", 0)))
                    }
                }
                if (results.isNotEmpty()) return results
            } catch (_: Exception) {}
        }
        return emptyList()
    }

    private fun searchYouTubeInnerTube(query: String, limit: Int): List<TrackItem> {
        val payload = JSONObject()
            .put("query", query)
            .put("context", JSONObject().put("client", JSONObject()
                .put("clientName", "WEB")
                .put("clientVersion", "2.20250101.00.00")
                .put("hl", "vi")
                .put("gl", "VN")))
            .toString()
        val body = httpPostJson(
            "https://www.youtube.com/youtubei/v1/search?prettyPrint=false",
            payload,
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36"
        ) ?: return emptyList()

        val out = mutableListOf<TrackItem>()
        val seen = HashSet<String>()
        try {
            collectVideoRenderers(JSONObject(body), out, seen, limit)
        } catch (e: Exception) {
            lastError = "Parse YT: ${e.message}"
        }
        return out
    }

    private fun collectVideoRenderers(node: Any?, out: MutableList<TrackItem>, seen: HashSet<String>, limit: Int) {
        if (out.size >= limit || node == null) return
        when (node) {
            is JSONObject -> {
                if (node.has("videoRenderer")) {
                    val vr = node.optJSONObject("videoRenderer")
                    if (vr != null) {
                        val vid = vr.optString("videoId", "")
                        val runs = vr.optJSONObject("title")?.optJSONArray("runs")
                        val title = runs?.optJSONObject(0)?.optString("text", "") ?: ""
                        val author = vr.optJSONObject("ownerText")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text", "YouTube") ?: "YouTube"
                        if (vid.length == 11 && title.isNotBlank() && seen.add(vid)) {
                            out.add(TrackItem(vid, title, author, 0))
                            if (out.size >= limit) return
                        }
                    }
                }
                val keys = node.keys()
                while (keys.hasNext() && out.size < limit) {
                    collectVideoRenderers(node.opt(keys.next()), out, seen, limit)
                }
            }
            is JSONArray -> {
                for (i in 0 until node.length()) {
                    if (out.size >= limit) break
                    collectVideoRenderers(node.opt(i), out, seen, limit)
                }
            }
        }
    }

    private fun resolveAudioUrl(videoId: String): String? {
        val clients = listOf(
            Triple("IOS", "19.29.1", "com.google.ios.youtube/19.29.1 (iPhone16,2; U; CPU iOS 17_5_1 like Mac OS X;)"),
            Triple("ANDROID_VR", "1.60.19", "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip")
        )
        for ((cName, cVer, ua) in clients) {
            val payload = JSONObject()
                .put("videoId", videoId)
                .put("contentCheckOk", true)
                .put("racyCheckOk", true)
                .put("context", JSONObject().put("client", JSONObject()
                    .put("clientName", cName)
                    .put("clientVersion", cVer)
                    .put("hl", "vi")
                    .put("gl", "VN")))
                .toString()
            val ytBody = httpPostJson("https://youtubei.googleapis.com/youtubei/v1/player?prettyPrint=false", payload, ua) ?: continue
            try {
                val streaming = JSONObject(ytBody).optJSONObject("streamingData") ?: continue
                val adaptive = streaming.optJSONArray("adaptiveFormats")
                if (adaptive != null) {
                    for (i in 0 until adaptive.length()) {
                        val f = adaptive.getJSONObject(i)
                        val url = f.optString("url", "")
                        if (url.isNotBlank() && f.optString("mimeType", "").startsWith("audio/mp4")) return url
                    }
                }
                val formats = streaming.optJSONArray("formats")
                if (formats != null && formats.length() > 0) {
                    val u = formats.getJSONObject(0).optString("url", "")
                    if (u.isNotBlank()) return u
                }
            } catch (_: Exception) {}
        }
        for (base in invidiousInstances) {
            val body = httpGet("$base/api/v1/videos/$videoId", 8000) ?: continue
            try {
                val formats = JSONObject(body).optJSONArray("adaptiveFormats") ?: continue
                for (i in 0 until formats.length()) {
                    val f = formats.getJSONObject(i)
                    val url = f.optString("url", "")
                    if (url.isNotBlank() && f.optString("type", "").startsWith("audio/mp4")) return url
                }
            } catch (_: Exception) {}
        }
        for (base in pipedInstances) {
            val body = httpGet("$base/streams/$videoId", 8000) ?: continue
            try {
                val streams = JSONObject(body).optJSONArray("audioStreams") ?: continue
                for (i in 0 until streams.length()) {
                    val s = streams.getJSONObject(i)
                    val url = s.optString("url", "")
                    if (url.isNotBlank() && s.optString("mimeType", "").contains("audio/mp4")) return url
                }
            } catch (_: Exception) {}
        }
        return null
    }

    fun searchAndPlay(query: String): String {
        val list = search(query, 3)
        if (list.isEmpty()) return "Không tìm thấy bài '$query' ($lastError)."
        val first = list[0]
        return playById(first.videoId, first.title, first.author)
    }

    @Synchronized
    fun playById(videoId: String, title: String, author: String = ""): String {
        val audioUrl = resolveAudioUrl(videoId)
            ?: return "Không lấy được luồng nhạc cho bài $title ($lastError)."
        stop()
        return try {
            val port = startLocalAudioProxy()
            proxyTargetUrl = audioUrl
            val localUrl = "http://127.0.0.1:$port/stream.m4a"
            val mp = MediaPlayer()
            @Suppress("DEPRECATION")
            mp.setAudioStreamType(AudioManager.STREAM_MUSIC)
            mp.setDataSource(localUrl)
            mp.setOnCompletionListener {
                isPlaying = false
                currentTitle = "Không có nhạc"
                currentAuthor = ""
            }
            mp.setOnErrorListener { _, what, extra ->
                lastError = "MediaPlayer error $what/$extra"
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
        if (mp.isPlaying) { mp.pause(); isPlaying = false; return "Đã tạm dừng nhạc." }
        return "Nhạc đang tạm dừng rồi."
    }

    @Synchronized
    fun resume(): String {
        val mp = mediaPlayer ?: return "Chưa có bài nhạc nào để phát tiếp."
        if (!mp.isPlaying) { mp.start(); isPlaying = true; return "Đã phát tiếp nhạc." }
        return "Nhạc vẫn đang phát."
    }

    @Synchronized
    fun stop(): String {
        try { mediaPlayer?.stop(); mediaPlayer?.release() } catch (_: Exception) {}
        mediaPlayer = null
        isPlaying = false
        currentTitle = "Không có nhạc"
        currentAuthor = ""
        return "Đã tắt nhạc."
    }

    @Synchronized
    fun duckForTts() {
        val mp = mediaPlayer ?: return
        if (mp.isPlaying) { mp.pause(); pausedForTts = true }
    }

    @Synchronized
    fun restoreAfterTts() {
        if (pausedForTts) {
            pausedForTts = false
            try { mediaPlayer?.start(); isPlaying = true } catch (_: Exception) {}
        }
    }

    fun setVolumePercent(percent: Int): String {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val pct = percent.coerceIn(0, 100)
        am.setStreamVolume(AudioManager.STREAM_MUSIC, ((pct * max) / 100.0).toInt().coerceIn(0, max), 0)
        return "Đã chỉnh âm lượng loa lên $pct phần trăm."
    }

    fun getVolumePercent(): Int {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        return (am.getStreamVolume(AudioManager.STREAM_MUSIC) * 100) / max
    }

    fun adjustVolume(deltaPercent: Int): String = setVolumePercent(getVolumePercent() + deltaPercent)
}
