package vn.binhoi.r1

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.Timer
import java.util.TimerTask
import java.util.concurrent.CopyOnWriteArrayList

data class AlarmItem(
    val id: String,
    val label: String,
    val triggerAtMs: Long,
    val timeText: String
)

class VietBotFeatures(
    private val configProvider: () -> AppConfig,
    private val onSpeakAlert: (String) -> Unit
) {
    private val alarms = CopyOnWriteArrayList<AlarmItem>()
    private val timer = Timer("BinhOiAlarmTimer", true)
    private val tz = TimeZone.getTimeZone("Asia/Ho_Chi_Minh")

    init {
        timer.scheduleAtFixedRate(object : TimerTask() {
            override fun run() {
                val now = System.currentTimeMillis()
                val due = alarms.filter { it.triggerAtMs <= now }
                for (item in due) {
                    alarms.remove(item)
                    onSpeakAlert("Bình Ơi nhắc bạn: ${item.label}")
                }
            }
        }, 5000L, 5000L)
    }

    fun getCurrentTimeVi(): String {
        val sdf = SimpleDateFormat("HH 'giờ' mm 'phút', 'ngày' dd 'tháng' MM 'năm' yyyy", Locale("vi", "VN"))
        sdf.timeZone = tz
        return "Bây giờ là ${sdf.format(Date())}."
    }

    fun getWeather(cityOverride: String = ""): String {
        val city = cityOverride.trim().ifEmpty { configProvider().weatherCity.ifEmpty { "Huế" } }
        return try {
            val enc = URLEncoder.encode(city, "UTF-8")
            val geoUrl = "https://geocoding-api.open-meteo.com/v1/search?name=$enc&count=1&language=vi&format=json"
            val geoResp = httpGet(geoUrl) ?: return "Không tra được vị trí $city."
            val results = JSONObject(geoResp).optJSONArray("results")
            if (results == null || results.length() == 0) return "Không tìm thấy địa điểm $city."
            val loc = results.getJSONObject(0)
            val lat = loc.getDouble("latitude")
            val lon = loc.getDouble("longitude")
            val name = loc.optString("name", city)

            val wUrl = "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon&current=temperature_2m,relative_humidity_2m,weather_code&timezone=Asia%2FHo_Chi_Minh"
            val wResp = httpGet(wUrl) ?: return "Không lấy được dữ liệu thời tiết cho $name."
            val cur = JSONObject(wResp).getJSONObject("current")
            val temp = cur.optDouble("temperature_2m", 0.0)
            val hum = cur.optInt("relative_humidity_2m", 0)
            val desc = weatherCodeVi(cur.optInt("weather_code", 0))
            "Thời tiết tại $name hiện tại $desc, nhiệt độ ${temp.toInt()} độ C, độ ẩm $hum phần trăm."
        } catch (e: Exception) {
            "Không lấy được thời tiết lúc này: ${e.message}"
        }
    }

    private fun weatherCodeVi(code: Int): String = when (code) {
        0 -> "trời quang đãng"
        1, 2 -> "ít mây"
        3 -> "nhiều mây"
        45, 48 -> "có sương mù"
        51, 53, 55 -> "có mưa phùn"
        61, 63, 65 -> "có mưa"
        80, 81, 82 -> "có mưa rào"
        95, 96, 99 -> "có dông"
        else -> "khá dễ chịu"
    }

    fun setCountdownTimer(minutes: Int, label: String): String {
        val mins = minutes.coerceIn(1, 720)
        val trigger = System.currentTimeMillis() + mins * 60_000L
        val sdf = SimpleDateFormat("HH:mm", Locale.US).apply { timeZone = tz }
        val text = label.trim().ifEmpty { "Đã hết $mins phút hẹn giờ" }
        alarms.add(AlarmItem("t_${System.currentTimeMillis()}", text, trigger, sdf.format(Date(trigger))))
        return "Đã đặt hẹn giờ $mins phút cho: $text."
    }

    fun setAlarmAt(hour: Int, minute: Int, label: String): String {
        val cal = Calendar.getInstance(tz).apply {
            set(Calendar.HOUR_OF_DAY, hour.coerceIn(0, 23))
            set(Calendar.MINUTE, minute.coerceIn(0, 59))
            set(Calendar.SECOND, 0)
            if (timeInMillis <= System.currentTimeMillis()) add(Calendar.DAY_OF_YEAR, 1)
        }
        val hhmm = String.format(Locale.US, "%02d:%02d", hour.coerceIn(0, 23), minute.coerceIn(0, 59))
        val text = label.trim().ifEmpty { "Báo thức lúc $hhmm" }
        alarms.add(AlarmItem("a_${System.currentTimeMillis()}", text, cal.timeInMillis, hhmm))
        return "Đã đặt báo thức lúc $hhmm với lời nhắc: $text."
    }

    fun deleteAlarm(id: String) {
        alarms.removeAll { it.id == id }
    }

    fun listAlarmsJson(): JSONArray {
        val arr = JSONArray()
        for (a in alarms) {
            arr.put(JSONObject().put("id", a.id).put("label", a.label).put("timeText", a.timeText))
        }
        return arr
    }

    fun listAlarmsText(): String {
        if (alarms.isEmpty()) return "Hiện chưa có báo thức hay hẹn giờ nào."
        return "Các báo thức đang đặt: " + alarms.joinToString("; ") { "${it.timeText} (${it.label})" }
    }

    private fun httpGet(urlStr: String): String? {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            connectTimeout = 7000
            readTimeout = 7000
            setRequestProperty("User-Agent", "Mozilla/5.0")
        }
        if (conn.responseCode !in 200..299) return null
        return conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
    }

    fun release() {
        timer.cancel()
    }
}
