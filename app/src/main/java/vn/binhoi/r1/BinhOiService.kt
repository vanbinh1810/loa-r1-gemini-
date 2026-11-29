package vn.binhoi.r1

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import android.util.Log
import org.conscrypt.Conscrypt
import java.security.Security
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

class BinhOiService : Service() {
    companion object {
        private const val TAG = "BinhOiService"
        private const val SAMPLE_RATE = 16000
    }

    private lateinit var configStore: ConfigStore
    private lateinit var tuyaClient: TuyaSmartLifeClient
    private lateinit var musicPlayer: YouTubeMusicPlayer
    private lateinit var features: VietBotFeatures
    private lateinit var geminiClient: GeminiClient
    private lateinit var ttsPlayer: SpeakerTtsPlayer
    private lateinit var webServer: WebConfigServer

    private var kws: KeywordSpotter? = null
    private var kwsStream: OnlineStream? = null
    private val running = AtomicBoolean(false)
    private val manualTrigger = AtomicBoolean(false)
    @Volatile private var currentStatus = "Đang khởi động..."

    override fun onCreate() {
        super.onCreate()
        try { Security.insertProviderAt(Conscrypt.newProvider(), 1) } catch (_: Throwable) {}
        startForegroundCompat()

        configStore = ConfigStore(this)
        tuyaClient = TuyaSmartLifeClient { configStore.load() }
        musicPlayer = YouTubeMusicPlayer(this)
        ttsPlayer = SpeakerTtsPlayer(this)
        features = VietBotFeatures({ configStore.load() }) { alertText ->
            Thread {
                musicPlayer.duckForTts()
                ttsPlayer.playWakeBeep()
                ttsPlayer.speak(alertText)
                musicPlayer.restoreAfterTts()
            }.start()
        }
        geminiClient = GeminiClient({ configStore.load() }, tuyaClient, musicPlayer, features)

        webServer = WebConfigServer(
            port = 8088,
            configStore = configStore,
            music = musicPlayer,
            features = features,
            onConfigUpdated = { initKws() },
            onChat = { msg ->
                val reply = try { geminiClient.askText(msg) } catch (e: Exception) { "Lỗi: ${e.message}" }
                if (!reply.startsWith("Đang phát bài ")) {
                    Thread {
                        musicPlayer.duckForTts()
                        ttsPlayer.speak(reply)
                        musicPlayer.restoreAfterTts()
                    }.start()
                }
                reply
            },
            onSwitchAction = { name, state ->
                try { tuyaClient.controlSwitch(name, state) } catch (e: Exception) { "Lỗi: ${e.message}" }
            },
            onTuyaSync = {
                try {
                    val synced = tuyaClient.syncDevicesFromSmartLife()
                    if (synced.isEmpty()) "Không tìm thấy thiết bị nào trong tài khoản SmartLife (kiểm tra lại Region và Link App Account trên iot.tuya.com)."
                    else {
                        val cur = configStore.load()
                        val merged = cur.switches.toMutableList()
                        for (s in synced) {
                            if (merged.none { it.deviceId == s.deviceId && it.dpCode == s.dpCode }) merged.add(s)
                        }
                        configStore.save(cur.copy(switches = merged))
                        "Đã đồng bộ thêm ${synced.size} thiết bị từ app SmartLife!"
                    }
                } catch (e: Exception) {
                    "Lỗi đồng bộ SmartLife: ${e.message}"
                }
            },
            onTriggerListen = { manualTrigger.set(true) },
            statusProvider = { currentStatus }
        )
        webServer.start()

        running.set(true)
        Thread {
            initKws()
            audioLoop()
        }.start()
    }

    private fun startForegroundCompat() {
        val channelId = "binh_oi_r1"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            nm?.createNotificationChannel(
                NotificationChannel(channelId, "Bình Ơi V2 Voice Service", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, channelId)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        val notif = builder
            .setContentTitle("Bình Ơi V2 đang hoạt động")
            .setContentText("Web điều khiển: cổng 8088")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .build()
        startForeground(101, notif)
    }

    @Synchronized
    private fun initKws() {
        try {
            kwsStream?.release()
            kws?.release()
            val cfg = configStore.load()
            val kwsCfg = KeywordSpotterConfig(
                featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
                modelConfig = OnlineModelConfig(
                    transducer = OnlineTransducerModelConfig(
                        encoder = "kws/encoder.onnx",
                        decoder = "kws/decoder.onnx",
                        joiner = "kws/joiner.onnx"
                    ),
                    tokens = "kws/tokens.txt",
                    numThreads = 2,
                    debug = false
                ),
                keywordsFile = "kws/keywords.txt",
                keywordsScore = cfg.wakeScore,
                keywordsThreshold = cfg.wakeThreshold
            )
            kws = KeywordSpotter(assetManager = assets, config = kwsCfg)
            kwsStream = kws?.createStream()
            currentStatus = "Sẵn sàng — Đang chờ câu gọi 'Bình Ơi' (YouTube + Gemini + SmartLife)"
        } catch (e: Throwable) {
            currentStatus = "Sẵn sàng (Web 8088 + Nút Micro) — KWS offline: ${e.message}"
            Log.e(TAG, "KWS init failed", e)
        }
    }

    private fun audioLoop() {
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(3200)

        val recorder = try {
            AudioRecord(
                MediaRecorder.AudioSource.MIC,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuf * 2
            )
        } catch (_: Throwable) {
            currentStatus = "Không mở được micro (vẫn dùng được Web 8088, YouTube & SmartLife)"
            return
        }

        val chunk = ShortArray(1600)
        val floats = FloatArray(chunk.size)
        try {
            recorder.startRecording()
            while (running.get()) {
                val read = recorder.read(chunk, 0, chunk.size)
                if (read <= 0) continue

                var triggered = manualTrigger.getAndSet(false)
                val spotter = kws
                val stream = kwsStream
                if (!triggered && spotter != null && stream != null) {
                    for (i in 0 until read) floats[i] = chunk[i] / 32768.0f
                    stream.acceptWaveform(floats, SAMPLE_RATE)
                    while (spotter.isReady(stream)) spotter.decode(stream)
                    if (spotter.getResult(stream).keyword.isNotBlank()) {
                        spotter.reset(stream)
                        triggered = true
                    }
                }
                if (triggered) handleVoiceCommand(recorder)
            }
        } catch (e: Throwable) {
            Log.e(TAG, "Audio loop error", e)
        } finally {
            try { recorder.stop(); recorder.release() } catch (_: Throwable) {}
        }
    }

    private fun handleVoiceCommand(recorder: AudioRecord) {
        currentStatus = "Đã nghe 'Bình Ơi'! Đang lắng nghe lệnh..."
        musicPlayer.duckForTts()
        ttsPlayer.playWakeBeep()

        val pcmOut = ByteArrayOutputStream()
        val buf = ShortArray(1600)
        val byteBuf = ByteBuffer.allocate(buf.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        var silentChunks = 0
        var heardSpeech = false

        for (i in 0 until 55) {
            val read = recorder.read(buf, 0, buf.size)
            if (read <= 0) break
            byteBuf.clear()
            var sumSq = 0.0
            for (j in 0 until read) {
                val s = buf[j]
                byteBuf.putShort(s)
                sumSq += s.toDouble() * s.toDouble()
            }
            pcmOut.write(byteBuf.array(), 0, read * 2)
            if (sqrt(sumSq / read) > 650.0) {
                heardSpeech = true
                silentChunks = 0
            } else {
                silentChunks++
            }
            if (heardSpeech && silentChunks >= 12) break
        }

        currentStatus = "Đang xử lý lệnh qua Gemini..."
        val wavBytes = wrapWav(pcmOut.toByteArray(), SAMPLE_RATE, 1, 16)
        val reply = try {
            geminiClient.askAudioWav(wavBytes)
        } catch (e: Exception) {
            "Xin lỗi, lỗi kết nối Gemini: ${e.message}"
        }
        currentStatus = "Bình Ơi: $reply"
        if (!reply.startsWith("Đang phát bài ")) {
            ttsPlayer.speak(reply)
            musicPlayer.restoreAfterTts()
        }
        currentStatus = "Sẵn sàng — Đang chờ câu gọi 'Bình Ơi'"
    }

    private fun wrapWav(pcm: ByteArray, sampleRate: Int, channels: Int, bitsPerSample: Int): ByteArray {
        val byteRate = sampleRate * channels * bitsPerSample / 8
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(36 + pcm.size)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1)
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort((channels * bitsPerSample / 8).toShort())
            putShort(bitsPerSample.toShort())
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(pcm.size)
        }.array()
        return header + pcm
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        running.set(false)
        webServer.stop()
        musicPlayer.stop()
        features.release()
        ttsPlayer.release()
        kwsStream?.release()
        kws?.release()
        super.onDestroy()
    }
}
