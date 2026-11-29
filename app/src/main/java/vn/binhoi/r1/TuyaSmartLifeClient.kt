package vn.binhoi.r1

import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.Normalizer
import java.util.Locale

class TuyaSmartLifeClient(private val configProvider: () -> AppConfig) {
    private var accessToken: String? = null
    private var tokenExpireAtMs: Long = 0L
    private var activeRegion: String = "us"

    private fun baseUrl(region: String): String = when (region.lowercase(Locale.ROOT)) {
        "eu" -> "https://px1.tuyaeu.com"
        "cn" -> "https://px1.tuyacn.com"
        else -> "https://px1.tuyaus.com"
    }

    private fun normalizeVi(text: String): String {
        val nfd = Normalizer.normalize(text.trim().lowercase(Locale.ROOT), Normalizer.Form.NFD)
        return nfd.replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
            .replace("đ", "d")
            .replace(Regex("\\s+"), " ")
    }

    @Synchronized
    fun loginAndGetToken(forceRefresh: Boolean = false): String {
        val now = System.currentTimeMillis()
        val existing = accessToken
        if (!forceRefresh && !existing.isNullOrEmpty() && now < tokenExpireAtMs - 120_000L) {
            return existing
        }
        val cfg = configProvider()
        if (cfg.smartLifeUser.isBlank() || cfg.smartLifePass.isBlank()) {
            throw IllegalStateException("Chưa nhập Email/SĐT và Mật khẩu tài khoản Smart Life.")
        }

        val regionsToTry = listOf(cfg.smartLifeRegion, "us", "eu", "cn").distinct()
        var lastErr = ""
        for (reg in regionsToTry) {
            try {
                val form = "userName=" + URLEncoder.encode(cfg.smartLifeUser, "UTF-8") +
                    "&password=" + URLEncoder.encode(cfg.smartLifePass, "UTF-8") +
                    "&countryCode=" + URLEncoder.encode(cfg.smartLifeCountry, "UTF-8") +
                    "&bizType=smart_life&from=tuya"
                val conn = (URL("${baseUrl(reg)}/homeassistant/auth.do").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 9000
                    readTimeout = 9000
                    setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                    doOutput = true
                    OutputStreamWriter(outputStream, Charsets.UTF_8).use { it.write(form) }
                }
                val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
                val text = stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                val json = JSONObject(text)
                if (json.has("access_token")) {
                    val tk = json.getString("access_token")
                    val exp = json.optLong("expires_in", 864000L)
                    accessToken = tk
                    tokenExpireAtMs = now + exp * 1000L
                    activeRegion = reg
                    return tk
                } else {
                    lastErr = json.optString("errorMsg", text)
                }
            } catch (e: Exception) {
                lastErr = e.message ?: e.toString()
            }
        }
        throw IllegalStateException("Đăng nhập Smart Life thất bại: $lastErr (Nếu bạn đăng nhập Smart Life bằng Google/Apple, hãy vào app Smart Life -> Tôi -> Cài đặt -> Tài khoản & bảo mật -> Đặt mật khẩu trước).")
    }

    private fun callSkill(namespace: String, name: String, extraPayload: JSONObject = JSONObject()): JSONObject {
        val token = loginAndGetToken()
        val payload = JSONObject(extraPayload.toString()).put("accessToken", token)
        val req = JSONObject()
            .put("header", JSONObject().put("name", name).put("namespace", namespace).put("payloadVersion", 1))
            .put("payload", payload)
        val conn = (URL("${baseUrl(activeRegion)}/homeassistant/skill").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 9000
            readTimeout = 9000
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            doOutput = true
            OutputStreamWriter(outputStream, Charsets.UTF_8).use { it.write(req.toString()) }
        }
        val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
        val text = stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        val json = JSONObject(text)
        val code = json.optJSONObject("header")?.optString("code", "") ?: ""
        if (code != "SUCCESS") {
            throw IllegalStateException("Smart Life trả về lỗi ($code): $text")
        }
        return json
    }

    fun syncDevicesFromSmartLife(): List<SwitchDevice> {
        loginAndGetToken(forceRefresh = true)
        val resp = callSkill("Discovery", "Discovery")
        val arr = resp.optJSONObject("payload")?.optJSONArray("devices") ?: JSONArray()
        val found = mutableListOf<SwitchDevice>()
        for (i in 0 until arr.length()) {
            val d = arr.getJSONObject(i)
            val id = d.optString("id", "")
            val name = d.optString("name", "").trim()
            val devType = d.optString("dev_type", "switch")
            if (id.isBlank() || name.isBlank()) continue
            val brightDp = if (devType == "light") "brightness" else ""
            found.add(SwitchDevice(name = name, aliases = listOf(name.lowercase(Locale.ROOT)), deviceId = id, dpCode = devType, brightnessDp = brightDp))
        }
        return found
    }

    private fun findSwitch(spokenName: String): Pair<SwitchDevice?, List<String>> {
        val cfg = configProvider()
        val query = normalizeVi(spokenName)
        val names = cfg.switches.map { it.name }
        for (sw in cfg.switches) {
            val all = (listOf(sw.name) + sw.aliases).map { normalizeVi(it) }
            if (query in all) return sw to names
        }
        for (sw in cfg.switches) {
            val all = (listOf(sw.name) + sw.aliases).map { normalizeVi(it) }
            if (all.any { it.isNotEmpty() && (query.contains(it) || it.contains(query)) }) return sw to names
        }
        return null to names
    }

    fun controlSwitch(deviceName: String, state: String): String {
        val (sw, names) = findSwitch(deviceName)
        if (sw == null) return "Không tìm thấy thiết bị $deviceName trong Smart Life. Hiện có: ${names.joinToString(", ")}."
        val norm = normalizeVi(state)
        val value = when (norm) {
            "on", "bat", "mo", "true", "1" -> 1
            "off", "tat", "dong", "false", "0" -> 0
            else -> return "Chỉ hỗ trợ bật hoặc tắt."
        }
        callSkill("control", "turnOnOff", JSONObject().put("devId", sw.deviceId).put("value", value))
        return "Đã ${if (value == 1) "bật" else "tắt"} ${sw.name} rồi."
    }

    fun setBrightness(deviceName: String, percent: Int): String {
        val (sw, names) = findSwitch(deviceName)
        if (sw == null) return "Không tìm thấy đèn $deviceName. Hiện có: ${names.joinToString(", ")}."
        val pct = percent.coerceIn(1, 100)
        callSkill("control", "brightnessSet", JSONObject().put("devId", sw.deviceId).put("value", pct))
        return "Đã chỉnh độ sáng ${sw.name} lên $pct phần trăm."
    }

    fun getStatus(deviceName: String): String {
        val (sw, names) = findSwitch(deviceName)
        if (sw == null) return "Không tìm thấy thiết bị $deviceName. Hiện có: ${names.joinToString(", ")}."
        val resp = callSkill("query", "QueryDevice", JSONObject().put("devId", sw.deviceId))
        val data = resp.optJSONObject("payload")?.optJSONObject("data")
        val state = data?.optBoolean("state", false) ?: false
        return "${sw.name} hiện đang ${if (state) "bật" else "tắt"}."
    }

    fun listSwitches(): String {
        val names = configProvider().switches.map { it.name }
        if (names.isEmpty()) return "Chưa đồng bộ thiết bị nào từ tài khoản Smart Life."
        return "Các thiết bị Smart Life hiện có: ${names.joinToString(", ")}."
    }
}
