package vn.binhoi.r1

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors

class WebConfigServer(
    private val port: Int,
    private val configStore: ConfigStore,
    private val music: YouTubeMusicPlayer,
    private val features: VietBotFeatures,
    private val onConfigUpdated: () -> Unit,
    private val onChat: (String) -> String,
    private val onSwitchAction: (String, String) -> String,
    private val onTuyaSync: () -> String,
    private val onTriggerListen: () -> Unit,
    private val statusProvider: () -> String
) {
    private var serverSocket: ServerSocket? = null
    private val pool = Executors.newCachedThreadPool()
    @Volatile private var running = false

    fun start() {
        if (running) return
        running = true
        pool.execute {
            try {
                serverSocket = ServerSocket(port)
                while (running) {
                    val client = serverSocket?.accept() ?: break
                    pool.execute { handle(client) }
                }
            } catch (_: Exception) {
            }
        }
    }

    fun stop() {
        running = false
        try { serverSocket?.close() } catch (_: Exception) {}
    }

    private fun handle(socket: Socket) {
        try {
            socket.soTimeout = 15000
            val input = socket.getInputStream()
            val headerBuf = ByteArrayOutputStream()
            var prev4 = 0
            while (true) {
                val b = input.read()
                if (b == -1) return
                headerBuf.write(b)
                prev4 = (prev4 shl 8) or (b and 0xFF)
                if (prev4 == 0x0D0A0D0A) break
            }
            val headerLines = String(headerBuf.toByteArray(), Charsets.ISO_8859_1).split("\r\n")
            val reqLine = headerLines.firstOrNull() ?: return
            val parts = reqLine.split(" ")
            if (parts.size < 2) return
            val method = parts[0]
            val path = parts[1].substringBefore("?")

            var contentLength = 0
            for (i in 1 until headerLines.size) {
                val line = headerLines[i]
                if (line.lowercase().startsWith("content-length:")) {
                    contentLength = line.substringAfter(":").trim().toIntOrNull() ?: 0
                }
            }
            val body = if (contentLength > 0) {
                val bodyBytes = ByteArray(contentLength)
                var read = 0
                while (read < contentLength) {
                    val r = input.read(bodyBytes, read, contentLength - read)
                    if (r <= 0) break
                    read += r
                }
                String(bodyBytes, 0, read, Charsets.UTF_8)
            } else ""

            when {
                method == "GET" && path == "/" -> sendResp(socket, "text/html; charset=utf-8", htmlPage())
                method == "GET" && path == "/api/config" -> {
                    val out = configStore.toJson(configStore.load())
                        .put("status", statusProvider())
                        .put("volume", music.getVolumePercent())
                        .put("nowPlaying", music.currentTitle)
                        .put("isPlaying", music.isPlaying)
                        .put("alarms", features.listAlarmsJson())
                    sendResp(socket, "application/json; charset=utf-8", out.toString())
                }
                method == "POST" && path == "/api/config" -> {
                    configStore.saveFromJsonString(body)
                    onConfigUpdated()
                    sendResp(socket, "application/json; charset=utf-8", JSONObject().put("ok", true).toString())
                }
                method == "POST" && path == "/api/chat" -> {
                    val msg = JSONObject(body).optString("message", "")
                    val reply = onChat(msg)
                    sendResp(socket, "application/json; charset=utf-8", JSONObject().put("reply", reply).toString())
                }
                method == "POST" && path == "/api/tuya/sync" -> {
                    val msg = onTuyaSync()
                    sendResp(socket, "application/json; charset=utf-8", JSONObject().put("result", msg).toString())
                }
                method == "POST" && path == "/api/switch" -> {
                    val j = JSONObject(body)
                    val res = onSwitchAction(j.optString("name", ""), j.optString("state", "on"))
                    sendResp(socket, "application/json; charset=utf-8", JSONObject().put("result", res).toString())
                }
                method == "POST" && path == "/api/listen" -> {
                    onTriggerListen()
                    sendResp(socket, "application/json; charset=utf-8", JSONObject().put("ok", true).toString())
                }
                method == "POST" && path == "/api/music/search" -> {
                    val q = JSONObject(body).optString("query", "")
                    val tracks = music.search(q, 8)
                    val arr = JSONArray()
                    tracks.forEach {
                        arr.put(JSONObject().put("videoId", it.videoId).put("title", it.title).put("author", it.author).put("duration", it.durationSec))
                    }
                    sendResp(socket, "application/json; charset=utf-8", JSONObject().put("items", arr).put("error", music.lastError).toString())
                }
                method == "POST" && path == "/api/music/play" -> {
                    val j = JSONObject(body)
                    val msg = music.playById(j.optString("videoId", ""), j.optString("title", ""), j.optString("author", ""))
                    sendResp(socket, "application/json; charset=utf-8", JSONObject().put("result", msg).put("nowPlaying", music.currentTitle).toString())
                }
                method == "POST" && path == "/api/music/control" -> {
                    val act = JSONObject(body).optString("action", "stop")
                    val msg = when (act) {
                        "pause" -> music.pause()
                        "resume" -> music.resume()
                        else -> music.stop()
                    }
                    sendResp(socket, "application/json; charset=utf-8", JSONObject().put("result", msg).put("nowPlaying", music.currentTitle).toString())
                }
                method == "POST" && path == "/api/volume" -> {
                    val pct = JSONObject(body).optInt("percent", 50)
                    val msg = music.setVolumePercent(pct)
                    sendResp(socket, "application/json; charset=utf-8", JSONObject().put("result", msg).toString())
                }
                method == "POST" && path == "/api/alarm/add" -> {
                    val j = JSONObject(body)
                    val msg = if (j.optInt("minutes", 0) > 0) {
                        features.setCountdownTimer(j.optInt("minutes"), j.optString("label", ""))
                    } else {
                        features.setAlarmAt(j.optInt("hour", 7), j.optInt("minute", 0), j.optString("label", ""))
                    }
                    sendResp(socket, "application/json; charset=utf-8", JSONObject().put("result", msg).put("alarms", features.listAlarmsJson()).toString())
                }
                method == "POST" && path == "/api/alarm/delete" -> {
                    features.deleteAlarm(JSONObject(body).optString("id", ""))
                    sendResp(socket, "application/json; charset=utf-8", JSONObject().put("ok", true).put("alarms", features.listAlarmsJson()).toString())
                }
                else -> sendResp(socket, "text/plain; charset=utf-8", "Not Found", 404)
            }
        } catch (e: Exception) {
            try {
                sendResp(socket, "application/json; charset=utf-8", JSONObject().put("error", e.message).toString(), 500)
            } catch (_: Exception) {}
        } finally {
            try { socket.close() } catch (_: Exception) {}
        }
    }

    private fun sendResp(socket: Socket, contentType: String, body: String, code: Int = 200) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val statusText = if (code == 200) "OK" else "Error"
        val header = "HTTP/1.1 $code $statusText\r\nContent-Type: $contentType\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
        val out = socket.getOutputStream()
        out.write(header.toByteArray(Charsets.US_ASCII))
        out.write(bytes)
        out.flush()
    }

    private fun htmlPage(): String = """<!DOCTYPE html>
<html lang="vi">
<head>
<meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Bình Ơi V2 — VietBot Cá Nhân Hoá (Phicomm R1)</title>
<style>
body{font-family:system-ui,sans-serif;background:#0b1120;color:#e2e8f0;margin:0;padding:16px}
.wrap{max-width:780px;margin:0 auto}
.tabs{display:flex;gap:8px;margin-bottom:14px;flex-wrap:wrap}
.tab{background:#1e293b;color:#cbd5e1;border:1px solid #334155;border-radius:10px;padding:10px 14px;cursor:pointer;font-weight:600}
.tab.active{background:#4f46e5;color:#fff;border-color:#6366f1}
.card{background:#151f32;border-radius:14px;padding:18px;margin-bottom:14px;border:1px solid #263449}
.panel{display:none}.panel.active{display:block}
h1{font-size:21px;margin:0 0 6px;color:#38bdf8}
h2{font-size:16px;margin:0 0 12px;color:#f8fafc}
label{display:block;font-size:13px;color:#94a3b8;margin:8px 0 4px}
input,select{width:100%;box-sizing:border-box;padding:10px;border-radius:8px;border:1px solid #334155;background:#0f172a;color:#f8fafc;font-size:14px}
button{background:#2563eb;color:#fff;border:0;border-radius:8px;padding:9px 14px;font-weight:600;cursor:pointer}
button.green{background:#16a34a}button.red{background:#dc2626}button.gray{background:#475569}
.row{display:flex;gap:8px;align-items:center;margin-bottom:8px;flex-wrap:wrap}
.sw-name{min-width:175px;font-weight:600;font-size:14px}
.status{font-size:13px;color:#34d399;margin-bottom:10px}
.track{display:flex;justify-content:space-between;align-items:center;padding:8px 10px;background:#0f172a;border-radius:8px;margin-top:6px;gap:8px}
</style>
</head>
<body>
<div class="wrap">
  <div class="card">
    <h1>Bình Ơi V2 — Phicomm R1 (YouTube + Gemini + SmartLife)</h1>
    <div id="st" class="status">Đang tải...</div>
    <div class="row">
      <button class="green" onclick="triggerListen()">Kích hoạt Micro nói ngay</button>
      <span style="font-size:13px;color:#94a3b8;margin-left:8px">Âm lượng: <b id="volVal">50</b>%</span>
      <input type="range" id="volRange" min="0" max="100" value="50" style="width:160px" onchange="setVol(this.value)">
    </div>
  </div>

  <div class="tabs">
    <div class="tab active" onclick="showTab('media', this)">Nhạc YouTube</div>
    <div class="tab" onclick="showTab('home', this)">Nhà Thông Minh (Tiệm)</div>
    <div class="tab" onclick="showTab('alarm', this)">Báo Thức & Hẹn Giờ</div>
    <div class="tab" onclick="showTab('sys', this)">Gemini & Hệ Thống</div>
  </div>

  <div id="panel_media" class="panel active">
    <div class="card">
      <h2>Đang phát: <span id="nowPlaying" style="color:#fbbf24">Không có nhạc</span></h2>
      <div class="row">
        <button class="gray" onclick="musicCtrl('pause')">Tạm dừng</button>
        <button class="green" onclick="musicCtrl('resume')">Phát tiếp</button>
        <button class="red" onclick="musicCtrl('stop')">Dừng hẳn</button>
      </div>
      <div class="row" style="margin-top:12px">
        <input id="ytQuery" placeholder="Nhập tên bài hát YouTube..." style="flex:1">
        <button onclick="searchYt()">Tìm nhạc</button>
      </div>
      <div id="ytResults"></div>
    </div>
    <div class="card">
      <h2>Nói chuyện / Ra lệnh nhanh với Bình Ơi</h2>
      <div class="row">
        <input id="chatMsg" placeholder="Ví dụ: Mở nhạc Sơn Tùng / Bật nóng lạnh tiệm / Thời tiết hôm nay?" style="flex:1">
        <button onclick="sendChat()">Gửi</button>
      </div>
      <div id="chatReply" style="margin-top:10px;color:#fde68a"></div>
    </div>
  </div>

  <div id="panel_home" class="panel">
    <div class="card">
      <h2>Liên kết trực tiếp tài khoản App Smart Life</h2>
      <label>Email hoặc Số điện thoại đăng nhập App Smart Life</label>
      <input id="smartLifeUser" placeholder="Ví dụ: email@gmail.com hoặc 09xxxxxxxx">
      <label>Mật khẩu App Smart Life</label>
      <input id="smartLifePass" type="password" placeholder="Mật khẩu tài khoản Smart Life">
      <div class="row" style="margin-top:8px">
        <div style="width:120px"><label>Mã quốc gia</label><input id="smartLifeCountry" value="84"></div>
        <div style="flex:1"><label>Khu vực máy chủ</label><select id="smartLifeRegion"><option value="us">us (Mỹ / Quốc tế)</option><option value="eu">eu (Châu Âu)</option><option value="cn">cn (Trung Quốc)</option></select></div>
      </div>
      <div class="row" style="margin-top:12px">
        <button class="green" onclick="loginAndSyncSmartLife()">Đăng nhập &amp; Đồng bộ thiết bị Smart Life</button>
      </div>
      <div style="font-size:12px;color:#94a3b8;margin-top:6px">Mẹo: Nếu tài khoản Smart Life của bạn trước đây đăng nhập bằng nút Google/Apple, vào app Smart Life trên điện thoại -&gt; Tôi -&gt; Cài đặt -&gt; Tài khoản &amp; bảo mật -&gt; Đặt mật khẩu rồi đăng nhập ở đây.</div>
    </div>
    <div class="card">
      <h2>Danh sách thiết bị Smart Life đã đồng bộ</h2>
      <div id="swList"></div>
    </div>
  </div>

  <div id="panel_alarm" class="panel">
    <div class="card">
      <h2>Đặt Báo Thức / Hẹn Giờ</h2>
      <div class="row">
        <input id="alHour" type="number" min="0" max="23" value="6" style="width:75px" placeholder="Giờ">
        <span>:</span>
        <input id="alMin" type="number" min="0" max="59" value="30" style="width:75px" placeholder="Phút">
        <input id="alLabel" placeholder="Lời nhắc (ví dụ: Thức dậy)" style="flex:1">
        <button class="green" onclick="addAlarm()">Đặt báo thức</button>
      </div>
      <div class="row" style="margin-top:10px">
        <input id="tmMin" type="number" min="1" max="720" value="15" style="width:95px" placeholder="Số phút">
        <input id="tmLabel" placeholder="Lời nhắc hẹn giờ (ví dụ: Tắt nóng lạnh)" style="flex:1">
        <button onclick="addTimer()">Đặt hẹn giờ</button>
      </div>
      <div id="alarmList" style="margin-top:12px"></div>
    </div>
  </div>

  <div id="panel_sys" class="panel">
    <div class="card">
      <h2>Cấu hình Google Gemini & Thời Tiết</h2>
      <label>Google AI Studio API Key (AIzaSy...)</label>
      <input id="geminiApiKey" placeholder="Dán key từ aistudio.google.com/apikey">
      <label>Model Gemini</label>
      <input id="geminiModel" value="gemini-3.5-flash-lite">
      <label>Tỉnh / Thành phố xem thời tiết</label>
      <input id="weatherCity" value="Huế">
      <label>Độ nhạy câu gọi "Bình Ơi" (0.15 - 0.45)</label>
      <input id="wakeThreshold" type="number" step="0.05" value="0.25">

      <button onclick="saveCfg()" style="margin-top:12px">Lưu toàn bộ cấu hình</button>
    </div>
  </div>
</div>

<script>
let currentCfg = null;
function showTab(id, el){
  document.querySelectorAll('.panel').forEach(p => p.classList.remove('active'));
  document.querySelectorAll('.tab').forEach(t => t.classList.remove('active'));
  document.getElementById('panel_' + id).classList.add('active');
  el.classList.add('active');
}
async function loadCfg(){
  const r = await fetch('/api/config');
  currentCfg = await r.json();
  document.getElementById('st').textContent = 'Trạng thái: ' + currentCfg.status;
  document.getElementById('nowPlaying').textContent = currentCfg.nowPlaying || 'Không có nhạc';
  document.getElementById('volRange').value = currentCfg.volume || 50;
  document.getElementById('volVal').textContent = currentCfg.volume || 50;
  document.getElementById('geminiApiKey').value = currentCfg.geminiApiKey || '';
  document.getElementById('geminiModel').value = currentCfg.geminiModel || 'gemini-3.5-flash-lite';
  document.getElementById('weatherCity').value = currentCfg.weatherCity || 'Huế';
  document.getElementById('wakeThreshold').value = currentCfg.wakeThreshold || 0.25;
  document.getElementById('smartLifeUser').value = currentCfg.smartLifeUser || '';
  document.getElementById('smartLifePass').value = currentCfg.smartLifePass || '';
  document.getElementById('smartLifeCountry').value = currentCfg.smartLifeCountry || '84';
  document.getElementById('smartLifeRegion').value = currentCfg.smartLifeRegion || 'us';

  const box = document.getElementById('swList');
  box.innerHTML = '';
  if(!currentCfg.switches.length){
    box.innerHTML = '<div style="color:#94a3b8;font-size:13px">Chưa có thiết bị. Hãy đăng nhập tài khoản Smart Life ở trên rồi bấm Đồng bộ.</div>';
  }
  currentCfg.switches.forEach((sw) => {
    const d = document.createElement('div');
    d.className = 'track';
    const sp = document.createElement('span');
    sp.className = 'sw-name';
    sp.textContent = sw.name;
    const btns = document.createElement('div');
    btns.className = 'row';
    btns.style.margin = '0';
    const bOn = document.createElement('button');
    bOn.className = 'green';
    bOn.textContent = 'Bật';
    bOn.onclick = () => testSw(sw.name, 'on');
    const bOff = document.createElement('button');
    bOff.className = 'red';
    bOff.textContent = 'Tắt';
    bOff.onclick = () => testSw(sw.name, 'off');
    btns.append(bOn, bOff);
    d.append(sp, btns);
    box.appendChild(d);
  });
  renderAlarms(currentCfg.alarms || []);
}
function renderAlarms(list){
  const box = document.getElementById('alarmList');
  box.innerHTML = '';
  if(!list.length){
    box.innerHTML = '<div style="color:#94a3b8;font-size:13px">Chưa có báo thức nào.</div>';
    return;
  }
  list.forEach(a => {
    const d = document.createElement('div');
    d.className = 'track';
    const sp = document.createElement('span');
    sp.textContent = a.timeText + ' — ' + a.label;
    const bDel = document.createElement('button');
    bDel.className = 'red';
    bDel.textContent = 'Xóa';
    bDel.onclick = () => delAlarm(a.id);
    d.append(sp, bDel);
    box.appendChild(d);
  });
}
async function saveCfg(){
  currentCfg.geminiApiKey = document.getElementById('geminiApiKey').value;
  currentCfg.geminiModel = document.getElementById('geminiModel').value;
  currentCfg.weatherCity = document.getElementById('weatherCity').value;
  currentCfg.wakeThreshold = parseFloat(document.getElementById('wakeThreshold').value) || 0.25;
  currentCfg.smartLifeUser = document.getElementById('smartLifeUser').value;
  currentCfg.smartLifePass = document.getElementById('smartLifePass').value;
  currentCfg.smartLifeCountry = document.getElementById('smartLifeCountry').value || '84';
  currentCfg.smartLifeRegion = document.getElementById('smartLifeRegion').value;
  await fetch('/api/config', {method:'POST', body: JSON.stringify(currentCfg)});
  alert('Đã lưu cấu hình Bình Ơi V2 thành công!');
  loadCfg();
}
async function testSw(name, state){
  const r = await fetch('/api/switch', {method:'POST', body: JSON.stringify({name, state})});
  const j = await r.json();
  alert(j.result || j.error);
}
async function sendChat(){
  const msg = document.getElementById('chatMsg').value;
  document.getElementById('chatReply').textContent = 'Đang hỏi Bình Ơi...';
  const r = await fetch('/api/chat', {method:'POST', body: JSON.stringify({message: msg})});
  const j = await r.json();
  document.getElementById('chatReply').textContent = 'Bình Ơi: ' + (j.reply || j.error);
  loadCfg();
}
async function searchYt(){
  const q = document.getElementById('ytQuery').value;
  const box = document.getElementById('ytResults');
  box.innerHTML = '<div style="margin-top:8px;color:#94a3b8">Đang tìm nhạc trên YouTube...</div>';
  const r = await fetch('/api/music/search', {method:'POST', body: JSON.stringify({query: q})});
  const j = await r.json();
  box.innerHTML = '';
  const items = j.items || [];
  if(!items.length){
    box.innerHTML = '<div style="margin-top:8px;color:#f87171">Không tìm thấy bài hát' + (j.error ? ' (' + j.error + ')' : '') + '</div>';
    return;
  }
  items.forEach(it => {
    const d = document.createElement('div');
    d.className = 'track';
    const info = document.createElement('div');
    const titleEl = document.createElement('b');
    titleEl.textContent = it.title || '';
    const authEl = document.createElement('div');
    authEl.style.fontSize = '12px';
    authEl.style.color = '#94a3b8';
    authEl.textContent = it.author || '';
    info.append(titleEl, authEl);
    const btn = document.createElement('button');
    btn.className = 'red';
    btn.textContent = 'Phát';
    btn.onclick = () => playYt(it.videoId, it.title, it.author);
    d.append(info, btn);
    box.appendChild(d);
  });
}
async function playYt(videoId, title, author){
  document.getElementById('nowPlaying').textContent = 'Đang tải: ' + title + '...';
  const r = await fetch('/api/music/play', {method:'POST', body: JSON.stringify({videoId, title, author})});
  const j = await r.json();
  document.getElementById('nowPlaying').textContent = j.nowPlaying || j.result;
}
async function musicCtrl(action){
  const r = await fetch('/api/music/control', {method:'POST', body: JSON.stringify({action})});
  const j = await r.json();
  document.getElementById('nowPlaying').textContent = j.nowPlaying || 'Không có nhạc';
}
async function setVol(v){
  document.getElementById('volVal').textContent = v;
  await fetch('/api/volume', {method:'POST', body: JSON.stringify({percent: parseInt(v, 10)})});
}
async function addAlarm(){
  const h = parseInt(document.getElementById('alHour').value, 10) || 6;
  const m = parseInt(document.getElementById('alMin').value, 10) || 0;
  const l = document.getElementById('alLabel').value;
  const r = await fetch('/api/alarm/add', {method:'POST', body: JSON.stringify({hour: h, minute: m, label: l})});
  const j = await r.json();
  renderAlarms(j.alarms || []);
  alert(j.result);
}
async function addTimer(){
  const m = parseInt(document.getElementById('tmMin').value, 10) || 15;
  const l = document.getElementById('tmLabel').value;
  const r = await fetch('/api/alarm/add', {method:'POST', body: JSON.stringify({minutes: m, label: l})});
  const j = await r.json();
  renderAlarms(j.alarms || []);
  alert(j.result);
}
async function delAlarm(id){
  const r = await fetch('/api/alarm/delete', {method:'POST', body: JSON.stringify({id})});
  const j = await r.json();
  renderAlarms(j.alarms || []);
}
async function loginAndSyncSmartLife(){
  currentCfg.smartLifeUser = document.getElementById('smartLifeUser').value;
  currentCfg.smartLifePass = document.getElementById('smartLifePass').value;
  currentCfg.smartLifeCountry = document.getElementById('smartLifeCountry').value || '84';
  currentCfg.smartLifeRegion = document.getElementById('smartLifeRegion').value;
  await fetch('/api/config', {method:'POST', body: JSON.stringify(currentCfg)});
  const r = await fetch('/api/tuya/sync', {method:'POST', body:'{}'});
  const j = await r.json();
  alert(j.result || j.error);
  loadCfg();
}
async function triggerListen(){
  await fetch('/api/listen', {method:'POST'});
}
loadCfg();
</script>
</body>
</html>"""
}