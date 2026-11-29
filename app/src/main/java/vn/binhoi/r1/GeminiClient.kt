package vn.binhoi.r1

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

class GeminiClient(
    private val configProvider: () -> AppConfig,
    private val tuya: TuyaSmartLifeClient,
    private val music: YouTubeMusicPlayer,
    private val features: VietBotFeatures
) {
    private fun toolsDeclaration(): JSONArray {
        val decls = JSONArray()
            .put(
                JSONObject()
                    .put("name", "control_smartlife_switch")
                    .put("description", "Bật hoặc tắt công tắc/đèn SmartLife tại Tiệm theo tên tiếng Việt.")
                    .put(
                        "parameters",
                        JSONObject().put("type", "OBJECT")
                            .put(
                                "properties",
                                JSONObject()
                                    .put("device_name", JSONObject().put("type", "STRING").put("description", "Tên thiết bị: Zigbee Bếp, Nóng Lạnh Tiệm, Đèn Phòng Ngủ, Sạc điện thoại phòng ngủ, Cổng USB phòng ngủ, Cửa Ngoài, Cửa Chính, Nhà xe"))
                                    .put("state", JSONObject().put("type", "STRING").put("enum", JSONArray().put("on").put("off")))
                            )
                            .put("required", JSONArray().put("device_name").put("state"))
                    )
            )
            .put(
                JSONObject()
                    .put("name", "set_smartlife_brightness")
                    .put("description", "Chỉnh độ sáng phần trăm (1-100) cho Đèn Phòng Ngủ.")
                    .put(
                        "parameters",
                        JSONObject().put("type", "OBJECT")
                            .put(
                                "properties",
                                JSONObject()
                                    .put("device_name", JSONObject().put("type", "STRING"))
                                    .put("percent", JSONObject().put("type", "INTEGER"))
                            )
                            .put("required", JSONArray().put("device_name").put("percent"))
                    )
            )
            .put(
                JSONObject()
                    .put("name", "get_smartlife_switch_status")
                    .put("description", "Kiểm tra công tắc SmartLife đang bật hay tắt.")
                    .put(
                        "parameters",
                        JSONObject().put("type", "OBJECT")
                            .put("properties", JSONObject().put("device_name", JSONObject().put("type", "STRING")))
                            .put("required", JSONArray().put("device_name"))
                    )
            )
            .put(
                JSONObject()
                    .put("name", "play_youtube_music")
                    .put("description", "Tìm và phát bài hát hoặc nhạc trên YouTube qua loa Phicomm R1.")
                    .put(
                        "parameters",
                        JSONObject().put("type", "OBJECT")
                            .put("properties", JSONObject().put("query", JSONObject().put("type", "STRING").put("description", "Tên bài hát hoặc ca sĩ cần mở")))
                            .put("required", JSONArray().put("query"))
                    )
            )
            .put(
                JSONObject()
                    .put("name", "control_music_playback")
                    .put("description", "Điều khiển nhạc đang phát: pause (tạm dừng), resume (phát tiếp), stop (tắt nhạc).")
                    .put(
                        "parameters",
                        JSONObject().put("type", "OBJECT")
                            .put("properties", JSONObject().put("action", JSONObject().put("type", "STRING").put("enum", JSONArray().put("pause").put("resume").put("stop"))))
                            .put("required", JSONArray().put("action"))
                    )
            )
            .put(
                JSONObject()
                    .put("name", "set_speaker_volume")
                    .put("description", "Chỉnh âm lượng loa theo phần trăm (0-100) hoặc tăng/giảm.")
                    .put(
                        "parameters",
                        JSONObject().put("type", "OBJECT")
                            .put(
                                "properties",
                                JSONObject()
                                    .put("percent", JSONObject().put("type", "INTEGER").put("description", "Mức âm lượng 0-100 nếu nói rõ số"))
                                    .put("direction", JSONObject().put("type", "STRING").put("enum", JSONArray().put("up").put("down")))
                            )
                    )
            )
            .put(
                JSONObject()
                    .put("name", "get_weather_info")
                    .put("description", "Xem thời tiết thực tế hôm nay theo tên tỉnh/thành phố (để trống sẽ lấy thành phố mặc định).")
                    .put(
                        "parameters",
                        JSONObject().put("type", "OBJECT")
                            .put("properties", JSONObject().put("city", JSONObject().put("type", "STRING")))
                    )
            )
            .put(
                JSONObject()
                    .put("name", "get_current_time")
                    .put("description", "Xem giờ và ngày tháng hiện tại ở Việt Nam.")
                    .put("parameters", JSONObject().put("type", "OBJECT").put("properties", JSONObject()))
            )
            .put(
                JSONObject()
                    .put("name", "set_alarm_or_timer")
                    .put("description", "Đặt báo thức theo giờ:phút hoặc đặt hẹn giờ đếm ngược theo số phút.")
                    .put(
                        "parameters",
                        JSONObject().put("type", "OBJECT")
                            .put(
                                "properties",
                                JSONObject()
                                    .put("minutes", JSONObject().put("type", "INTEGER").put("description", "Số phút hẹn giờ đếm ngược"))
                                    .put("hour", JSONObject().put("type", "INTEGER").put("description", "Giờ báo thức 0-23"))
                                    .put("minute", JSONObject().put("type", "INTEGER").put("description", "Phút báo thức 0-59"))
                                    .put("label", JSONObject().put("type", "STRING").put("description", "Nội dung nhắc nhở"))
                            )
                    )
            )

        return JSONArray().put(JSONObject().put("functionDeclarations", decls))
    }

    fun askText(prompt: String): String {
        val parts = JSONArray().put(JSONObject().put("text", prompt))
        return runConversation(parts)
    }

    fun askAudioWav(wavBytes: ByteArray): String {
        val b64 = Base64.encodeToString(wavBytes, Base64.NO_WRAP)
        val parts = JSONArray()
            .put(JSONObject().put("text", "Nghe câu lệnh tiếng Việt của người dùng và trả lời ngắn gọn. Nếu là lệnh nhà thông minh, mở nhạc YouTube, âm lượng, báo thức, giờ hay thời tiết thì gọi tool ngay."))
            .put(JSONObject().put("inline_data", JSONObject().put("mime_type", "audio/wav").put("data", b64)))
        return runConversation(parts)
    }

    private fun runConversation(userParts: JSONArray): String {
        val cfg = configProvider()
        if (cfg.geminiApiKey.isBlank()) return "Bạn chưa nhập Gemini API Key trên trang cấu hình cổng 8088."

        val contents = JSONArray().put(JSONObject().put("role", "user").put("parts", userParts))
        val firstResp = callGenerateContent(cfg, contents)
        val modelContent = firstResp.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")
            ?: return "Bình Ơi chưa nhận được phản hồi từ Gemini."
        val parts = modelContent.optJSONArray("parts") ?: JSONArray()

        var functionCall: JSONObject? = null
        val textSb = StringBuilder()
        for (i in 0 until parts.length()) {
            val p = parts.getJSONObject(i)
            if (p.has("functionCall")) functionCall = p.getJSONObject("functionCall")
            if (p.has("text")) textSb.append(p.getString("text"))
        }

        if (functionCall != null) {
            val fnName = functionCall.getString("name")
            val args = functionCall.optJSONObject("args") ?: JSONObject()
            val toolResult = try {
                when (fnName) {
                    "control_smartlife_switch" -> tuya.controlSwitch(args.optString("device_name", ""), args.optString("state", ""))
                    "set_smartlife_brightness" -> tuya.setBrightness(args.optString("device_name", "Đèn Phòng Ngủ"), args.optInt("percent", 50))
                    "get_smartlife_switch_status" -> tuya.getStatus(args.optString("device_name", ""))
                    "play_youtube_music" -> music.searchAndPlay(args.optString("query", ""))
                    "control_music_playback" -> when (args.optString("action", "stop")) {
                        "pause" -> music.pause()
                        "resume" -> music.resume()
                        else -> music.stop()
                    }
                    "set_speaker_volume" -> when {
                        args.has("percent") -> music.setVolumePercent(args.optInt("percent", 50))
                        args.optString("direction") == "up" -> music.adjustVolume(15)
                        else -> music.adjustVolume(-15)
                    }
                    "get_weather_info" -> features.getWeather(args.optString("city", ""))
                    "get_current_time" -> features.getCurrentTimeVi()
                    "set_alarm_or_timer" -> when {
                        args.has("minutes") && args.optInt("minutes", 0) > 0 ->
                            features.setCountdownTimer(args.optInt("minutes"), args.optString("label", ""))
                        args.has("hour") ->
                            features.setAlarmAt(args.optInt("hour"), args.optInt("minute", 0), args.optString("label", ""))
                        else -> features.listAlarmsText()
                    }
                    else -> "Không hỗ trợ công cụ $fnName."
                }
            } catch (e: Exception) {
                "Lỗi thực hiện lệnh: ${e.message}"
            }

            // For music playback, return immediately so TTS doesn't interrupt the song
            if (fnName == "play_youtube_music") return toolResult

            contents.put(modelContent)
            contents.put(
                JSONObject().put("role", "user").put(
                    "parts",
                    JSONArray().put(
                        JSONObject().put(
                            "functionResponse",
                            JSONObject().put("name", fnName).put("response", JSONObject().put("result", toolResult))
                        )
                    )
                )
            )
            return try {
                val secondResp = callGenerateContent(cfg, contents)
                val secondParts = secondResp.optJSONArray("candidates")?.optJSONObject(0)
                    ?.optJSONObject("content")?.optJSONArray("parts")
                val finalSb = StringBuilder()
                if (secondParts != null) {
                    for (i in 0 until secondParts.length()) {
                        val p = secondParts.getJSONObject(i)
                        if (p.has("text")) finalSb.append(p.getString("text"))
                    }
                }
                finalSb.toString().trim().ifEmpty { toolResult }
            } catch (_: Exception) {
                toolResult
            }
        }
        return textSb.toString().trim().ifEmpty { "Dạ, Bình Ơi chưa nghe rõ." }
    }

    private fun callGenerateContent(cfg: AppConfig, contents: JSONArray): JSONObject {
        val url = "https://generativelanguage.googleapis.com/v1beta/models/${cfg.geminiModel}:generateContent?key=${cfg.geminiApiKey}"
        val body = JSONObject()
            .put("system_instruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", cfg.systemPrompt))))
            .put("contents", contents)
            .put("tools", toolsDeclaration())
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15000
            readTimeout = 25000
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            doOutput = true
            OutputStreamWriter(outputStream, Charsets.UTF_8).use { it.write(body.toString()) }
        }
        val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
        val text = stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        if (conn.responseCode !in 200..299) {
            throw IllegalStateException("Gemini lỗi ${conn.responseCode}: $text")
        }
        return JSONObject(text)
    }
}
