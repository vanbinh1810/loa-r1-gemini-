package vn.binhoi.r1

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class SwitchDevice(
    val name: String,
    val aliases: List<String>,
    val deviceId: String,
    val dpCode: String,
    val brightnessDp: String = ""
)

data class AppConfig(
    val assistantName: String = "Bình Ơi",
    val geminiApiKey: String = "",
    val geminiModel: String = "gemini-3.5-flash-lite",
    val weatherCity: String = "Huế",
    val systemPrompt: String = DEFAULT_PROMPT,
    val tuyaRegion: String = "us",
    val tuyaAccessId: String = "",
    val tuyaAccessSecret: String = "",
    val wakeThreshold: Float = 0.25f,
    val wakeScore: Float = 1.5f,
    val switches: List<SwitchDevice> = defaultSwitches()
) {
    companion object {
        const val DEFAULT_PROMPT =
            "Bạn là trợ lý giọng nói thông minh tên là Bình Ơi, chạy trên loa Phicomm R1 tại Tiệm. " +
            "Trả lời ngắn gọn, tự nhiên bằng tiếng Việt (1-2 câu ngắn khi xác nhận lệnh). " +
            "Bạn có đầy đủ công cụ như VietBot: điều khiển công tắc SmartLife (bật/tắt/chỉnh sáng), phát nhạc YouTube, " +
            "điều khiển phát nhạc (tạm dừng/tiếp tục/dừng), chỉnh âm lượng loa, đặt báo thức/hẹn giờ, xem giờ và thời tiết thực tế. " +
            "Luôn gọi đúng công cụ khi người dùng ra lệnh."

        fun defaultSwitches(): List<SwitchDevice> = listOf(
            SwitchDevice("Zigbee Bếp", listOf("bếp", "đèn bếp", "công tắc bếp", "zigbee bếp"), "", "switch_1"),
            SwitchDevice("Nóng Lạnh Tiệm", listOf("nóng lạnh", "bình nóng lạnh", "máy nước nóng"), "", "switch_1"),
            SwitchDevice("Đèn Phòng Ngủ", listOf("đèn ngủ", "đèn phòng ngủ"), "", "switch_led", "bright_value_v2"),
            SwitchDevice("Sạc điện thoại phòng ngủ", listOf("sạc phòng ngủ", "ổ cắm phòng ngủ", "sạc dthoai phòng ngủ"), "", "switch_1"),
            SwitchDevice("Cổng USB phòng ngủ", listOf("usb phòng ngủ", "sạc usb", "cổng usb"), "", "switch_usb1"),
            SwitchDevice("Cửa Ngoài", listOf("đèn cửa ngoài", "công tắc cửa ngoài"), "", "switch_1"),
            SwitchDevice("Cửa Chính", listOf("đèn cửa chính", "công tắc cửa chính"), "", "switch_2"),
            SwitchDevice("Nhà xe", listOf("đèn nhà xe", "công tắc nhà xe", "gara"), "", "switch_3")
        )
    }
}

class ConfigStore(context: Context) {
    private val file: File = run {
        val ext = File("/sdcard/binh_oi_config.json")
        try {
            if (ext.exists() || ext.parentFile?.canWrite() == true) ext
            else File(context.filesDir, "binh_oi_config.json")
        } catch (_: Exception) {
            File(context.filesDir, "binh_oi_config.json")
        }
    }

    @Synchronized
    fun load(): AppConfig {
        if (!file.exists()) {
            val def = AppConfig()
            save(def)
            return def
        }
        return try {
            val obj = JSONObject(file.readText(Charsets.UTF_8))
            val swArr = obj.optJSONArray("switches")
            val switches = mutableListOf<SwitchDevice>()
            if (swArr != null) {
                for (i in 0 until swArr.length()) {
                    val item = swArr.getJSONObject(i)
                    val alArr = item.optJSONArray("aliases")
                    val aliases = mutableListOf<String>()
                    if (alArr != null) {
                        for (j in 0 until alArr.length()) aliases.add(alArr.getString(j))
                    }
                    switches.add(
                        SwitchDevice(
                            name = item.optString("name", ""),
                            aliases = aliases,
                            deviceId = item.optString("deviceId", ""),
                            dpCode = item.optString("dpCode", "switch_1"),
                            brightnessDp = item.optString("brightnessDp", "")
                        )
                    )
                }
            }
            AppConfig(
                assistantName = obj.optString("assistantName", "Bình Ơi"),
                geminiApiKey = obj.optString("geminiApiKey", ""),
                geminiModel = obj.optString("geminiModel", "gemini-3.5-flash-lite"),
                weatherCity = obj.optString("weatherCity", "Huế"),
                systemPrompt = obj.optString("systemPrompt", AppConfig.DEFAULT_PROMPT),
                tuyaRegion = obj.optString("tuyaRegion", "us"),
                tuyaAccessId = obj.optString("tuyaAccessId", ""),
                tuyaAccessSecret = obj.optString("tuyaAccessSecret", ""),
                wakeThreshold = obj.optDouble("wakeThreshold", 0.25).toFloat(),
                wakeScore = obj.optDouble("wakeScore", 1.5).toFloat(),
                switches = if (switches.isEmpty()) AppConfig.defaultSwitches() else switches
            )
        } catch (_: Exception) {
            AppConfig()
        }
    }

    @Synchronized
    fun save(cfg: AppConfig) {
        file.writeText(toJson(cfg).toString(2), Charsets.UTF_8)
    }

    fun toJson(cfg: AppConfig): JSONObject {
        val swArr = JSONArray()
        cfg.switches.forEach { sw ->
            val al = JSONArray()
            sw.aliases.forEach { al.put(it) }
            swArr.put(
                JSONObject()
                    .put("name", sw.name)
                    .put("aliases", al)
                    .put("deviceId", sw.deviceId)
                    .put("dpCode", sw.dpCode)
                    .put("brightnessDp", sw.brightnessDp)
            )
        }
        return JSONObject()
            .put("assistantName", cfg.assistantName)
            .put("geminiApiKey", cfg.geminiApiKey)
            .put("geminiModel", cfg.geminiModel)
            .put("weatherCity", cfg.weatherCity)
            .put("systemPrompt", cfg.systemPrompt)
            .put("tuyaRegion", cfg.tuyaRegion)
            .put("tuyaAccessId", cfg.tuyaAccessId)
            .put("tuyaAccessSecret", cfg.tuyaAccessSecret)
            .put("wakeThreshold", cfg.wakeThreshold.toDouble())
            .put("wakeScore", cfg.wakeScore.toDouble())
            .put("switches", swArr)
    }

    fun saveFromJsonString(rawJson: String): AppConfig {
        val obj = JSONObject(rawJson)
        val current = load()
        val swArr = obj.optJSONArray("switches")
        val switches = if (swArr != null) {
            val list = mutableListOf<SwitchDevice>()
            for (i in 0 until swArr.length()) {
                val item = swArr.getJSONObject(i)
                val alArr = item.optJSONArray("aliases")
                val aliases = mutableListOf<String>()
                if (alArr != null) {
                    for (j in 0 until alArr.length()) aliases.add(alArr.getString(j))
                }
                list.add(
                    SwitchDevice(
                        name = item.optString("name", ""),
                        aliases = aliases,
                        deviceId = item.optString("deviceId", "").trim(),
                        dpCode = item.optString("dpCode", "switch_1").trim(),
                        brightnessDp = item.optString("brightnessDp", "").trim()
                    )
                )
            }
            list
        } else current.switches

        val updated = AppConfig(
            assistantName = obj.optString("assistantName", current.assistantName),
            geminiApiKey = obj.optString("geminiApiKey", current.geminiApiKey).trim(),
            geminiModel = obj.optString("geminiModel", current.geminiModel).trim().ifEmpty { "gemini-3.5-flash-lite" },
            weatherCity = obj.optString("weatherCity", current.weatherCity).trim().ifEmpty { "Huế" },
            systemPrompt = obj.optString("systemPrompt", current.systemPrompt),
            tuyaRegion = obj.optString("tuyaRegion", current.tuyaRegion).trim().lowercase(),
            tuyaAccessId = obj.optString("tuyaAccessId", current.tuyaAccessId).trim(),
            tuyaAccessSecret = obj.optString("tuyaAccessSecret", current.tuyaAccessSecret).trim(),
            wakeThreshold = obj.optDouble("wakeThreshold", current.wakeThreshold.toDouble()).toFloat(),
            wakeScore = obj.optDouble("wakeScore", current.wakeScore.toDouble()).toFloat(),
            switches = switches
        )
        save(updated)
        return updated
    }
}
