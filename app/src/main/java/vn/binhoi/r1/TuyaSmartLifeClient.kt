package vn.binhoi.r1

import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

class TuyaSmartLifeClient(private val configProvider: () -> AppConfig) {
    private var cachedToken: String? = null
    private var tokenExpireAtMs: Long = 0L

    private fun baseUrl(region: String): String = when (region.lowercase(Locale.ROOT)) {
        "us" -> "https://openapi.tuyaus.com"
        "eu" -> "https://openapi.tuyaeu.com"
        "cn" -> "https://openapi.tuyacn.com"
        "in" -> "https://openapi.tuyain.com"
        else -> "https://openapi-sg.iotbing.com"
    }

    private fun normalizeVi(text: String): String {
        val nfd = Normalizer.normalize(text.trim().lowercase(Locale.ROOT), Normalizer.Form.NFD)
        return nfd.replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
            .replace("đ", "d")
            .replace(Regex("\\s+"), " ")
    }

    private fun sha256Hex(data: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        return md.digest(data.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }

    private fun hmacSha256Hex(secret: String, payload: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return mac.doFinal(payload.toByteArray(Charsets.UTF_8)).joinToString("") { "%02X".format(it) }
    }

    private fun request(method: String, urlPath: String, body: String? = null, useToken: Boolean = true): JSONObject {
        val cfg = configProvider()
        if (cfg.tuyaAccessId.isBlank() || cfg.tuyaAccessSecret.isBlank()) {
            throw IllegalStateException("Chưa nhập Tuya Access ID hoặc Access Secret.")
        }
        val token = if (useToken) getToken() else ""
        val bodyStr = body ?: ""
        val ts = System.currentTimeMillis().toString()
        val stringToSign = "${method.uppercase(Locale.ROOT)}\n${sha256Hex(bodyStr)}\n\n$urlPath"
        val sign = hmacSha256Hex(cfg.tuyaAccessSecret, "${cfg.tuyaAccessId}$token$ts$stringToSign")

        val conn = (URL(baseUrl(cfg.tuyaRegion) + urlPath).openConnection() as HttpURLConnection).apply {
            requestMethod = method.uppercase(Locale.ROOT)
            connectTimeout = 8000
            readTimeout = 8000
            setRequestProperty("client_id", cfg.tuyaAccessId)
            setRequestProperty("sign", sign)
            setRequestProperty("t", ts)
            setRequestProperty("sign_method", "HMAC-SHA256")
            if (useToken) setRequestProperty("access_token", token)
            if (body != null) {
                setRequestProperty("Content-Type", "application/json")
                doOutput = true
                OutputStreamWriter(outputStream, Charsets.UTF_8).use { it.write(bodyStr) }
            }
        }
        val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
        val text = stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        val json = JSONObject(text)
        if (!json.optBoolean("success", false)) {
            throw IllegalStateException("Tuya API báo lỗi: ${json.optString("msg", text)}")
        }
        return json
    }

    private fun getToken(): String {
        val now = System.currentTimeMillis()
        val existing = cachedToken
        if (!existing.isNullOrEmpty() && now < tokenExpireAtMs - 60_000L) return existing
        val resp = request("GET", "/v1.0/token?grant_type=1", useToken = false)
        val res = resp.getJSONObject("result")
        val tk = res.getString("access_token")
        val expireSec = res.optLong("expire_time", 7200L)
        cachedToken = tk
        tokenExpireAtMs = now + expireSec * 1000L
        return tk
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
        if (sw == null) return "Không tìm thấy công tắc $deviceName. Hiện có: ${names.joinToString(", ")}."
        if (sw.deviceId.isBlank()) return "Thiết bị ${sw.name} chưa điền Device ID."
        val norm = normalizeVi(state)
        val value = when (norm) {
            "on", "bat", "mo", "true", "1" -> true
            "off", "tat", "dong", "false", "0" -> false
            else -> return "Trạng thái không hợp lệ, chỉ hỗ trợ bật hoặc tắt."
        }
        val cmd = JSONObject().put("commands", JSONArray().put(JSONObject().put("code", sw.dpCode).put("value", value)))
        request("POST", "/v1.0/iot-03/devices/${sw.deviceId}/commands", cmd.toString())
        return "Đã ${if (value) "bật" else "tắt"} ${sw.name} rồi."
    }

    fun setBrightness(deviceName: String, percent: Int): String {
        val (sw, names) = findSwitch(deviceName)
        if (sw == null) return "Không tìm thấy đèn $deviceName. Hiện có: ${names.joinToString(", ")}."
        if (sw.brightnessDp.isBlank()) return "${sw.name} không hỗ trợ chỉnh độ sáng."
        if (sw.deviceId.isBlank()) return "Thiết bị ${sw.name} chưa điền Device ID."
        val pct = percent.coerceIn(1, 100)
        val tuyaVal = (pct * 10).coerceIn(10, 1000)
        val cmds = JSONArray()
            .put(JSONObject().put("code", sw.dpCode).put("value", true))
            .put(JSONObject().put("code", sw.brightnessDp).put("value", tuyaVal))
        request("POST", "/v1.0/iot-03/devices/${sw.deviceId}/commands", JSONObject().put("commands", cmds).toString())
        return "Đã chỉnh độ sáng ${sw.name} lên $pct phần trăm."
    }

    fun getStatus(deviceName: String): String {
        val (sw, names) = findSwitch(deviceName)
        if (sw == null) return "Không tìm thấy thiết bị $deviceName. Hiện có: ${names.joinToString(", ")}."
        if (sw.deviceId.isBlank()) return "Thiết bị ${sw.name} chưa điền Device ID."
        val resp = request("GET", "/v1.0/iot-03/devices/${sw.deviceId}/status")
        val arr = resp.optJSONArray("result") ?: JSONArray()
        for (i in 0 until arr.length()) {
            val item = arr.getJSONObject(i)
            if (item.optString("code") == sw.dpCode) {
                return "${sw.name} hiện đang ${if (item.optBoolean("value")) "bật" else "tắt"}."
            }
        }
        return "Không đọc được trạng thái của ${sw.name}."
    }

    fun listSwitches(): String = "Các thiết bị tại Tiệm gồm: ${configProvider().switches.joinToString(", ") { it.name }}."

    fun syncDevicesFromSmartLife(): List<SwitchDevice> {
        val resp = try {
            request("GET", "/v2.0/cloud/thing/device?page_size=20")
        } catch (_: Exception) {
            request("GET", "/v1.0/devices?page_no=1&page_size=20")
        }
        val arr = resp.optJSONArray("result") ?: JSONArray()
        val found = mutableListOf<SwitchDevice>()
        for (i in 0 until arr.length()) {
            val d = arr.getJSONObject(i)
            val id = d.optString("id", "")
            val name = d.optString("customName", "").ifBlank { d.optString("name", "Thiết bị") }
            val category = d.optString("category", "")
            if (id.isBlank()) continue
            val dp = when {
                category in listOf("dj", "dd", "fwd", "xdd") -> "switch_led"
                else -> "switch_1"
            }
            val brightDp = if (dp == "switch_led") "bright_value_v2" else ""
            found.add(SwitchDevice(name, listOf(name.lowercase(Locale.ROOT)), id, dp, brightDp))
        }
        return found
    }
}
