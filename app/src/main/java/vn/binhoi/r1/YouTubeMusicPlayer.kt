package vn.binhoi.r1

import android.content.Context
import android.media.AudioManager
import android.media.MediaPlayer
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URL
import java.util.concurrent.Executors

data class TrackItem(
    val videoId: String,
    val title: String,
    val author: String,
    val durationSec: Int
)

private class SimpleHttpDownloader : Downloader() {
    override fun execute(request: Request): Response {
        val conn = (URL(request.url()).openConnection() as HttpURLConnection).apply {
            requestMethod = request.httpMethod()
            connectTimeout = 12000
            readTimeout = 15000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/125.0.0.0 Safari/537.36")
            for ((k, vals) in request.headers()) {
                for (v in vals) addRequestProperty(k, v)
            }
            val data = request.dataToSend()
            if (data != null && data.isNotEmpty()) {
                doOutput = true
                outputStream.use { os: OutputStream -> os.write(data) }
            }
        }
        val code = conn.responseCode
        val msg = conn.responseMessage ?: ""
        val stream = if (code in 200..399) conn.inputStream else conn.errorStream
        val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
        val respHeaders = mutableMapOf<String, List<String>>()
        for ((k, v) in conn.headerFields) {
            if (k != null && v != null) respHeaders[k] = v
        }
        return Response(code, msg, respHeaders, body, conn.url.toString())
    }
}

class YouTubeMusicPlayer(private val context: Context) {
    private var mediaPlayer: MediaPlayer? = null
    private var proxySocket: ServerSocket? = null
    private val proxyPool = Executors.newCachedThreadPool()
    @Volatile private var proxyTargetUrl: String = ""
    @Volatile var currentTitle: String = "Không có nhạc"
    @Volatile var currentAuthor: String = ""
    @Volatile var isPlaying: Boolean = false
    @Volatile var lastError: String = ""
    private var pausedForTts: Boolean = false

    init {
        try {
            NewPipe.init(SimpleHttpDownloader(), Localization("vi", "VN"))
        } catch (_: Throwable) {
        }
    }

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
                connectTimeout = 12000
                readTimeout = 20000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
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

    fun search(query: String, limit: Int = 8): List<TrackItem> {
        lastError = ""
        return try {
            val extractor = ServiceList.YouTube.getSearchExtractor(query)
            extractor.fetchPage()
            val out = mutableListOf<TrackItem>()
            for (item in extractor.initialPage.items) {
                if (item is StreamInfoItem) {
                    val vid = item.url.substringAfter("v=").substringBefore("&")
                    if (vid.isNotBlank()) {
                        out.add(TrackItem(vid, item.name ?: "Không rõ", item.uploaderName ?: "YouTube", item.duration.toInt()))
                        if (out.size >= limit) break
                    }
                }
            }
            out
        } catch (e: Throwable) {
            lastError = "${e.javaClass.simpleName}: ${e.message}"
            emptyList()
        }
    }

    private fun resolveAudioUrl(videoId: String): String? {
        return try {
            val info = StreamInfo.getInfo(ServiceList.YouTube, "https://www.youtube.com/watch?v=$videoId")
            val audioStreams = info.audioStreams
            // Prefer m4a (audio/mp4) for Android 5.1 MediaPlayer compatibility
            val m4a = audioStreams.firstOrNull { it.format?.mimeType?.contains("mp4", true) == true && !it.content.isNullOrBlank() }
            if (m4a != null) return m4a.content
            val anyAudio = audioStreams.firstOrNull { !it.content.isNullOrBlank() }
            if (anyAudio != null) return anyAudio.content
            val muxed = info.videoStreams.firstOrNull { !it.content.isNullOrBlank() }
            muxed?.content
        } catch (e: Throwable) {
            lastError = "${e.javaClass.simpleName}: ${e.message}"
            null
        }
    }

    fun searchAndPlay(query: String): String {
        val list = search(query, 3)
        if (list.isEmpty()) return "Không tìm thấy bài '$query' ($lastError)."
        val first = list[0]
        return playById(first.videoId, first.title, first.author)
    }

    @Synchronized
    fun playById(videoId: String, title: String, author: String = ""): String {
        lastError = ""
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
