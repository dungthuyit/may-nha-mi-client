package dev.maynha.client

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URL
import java.text.SimpleDateFormat
import java.util.*

internal const val PANEL_PORT = 8766
internal const val CLIENT_VERSION = "0.4.1"

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        applyFullscreen()
        setContent { ClientScreen(window) }
    }
    override fun onResume() { super.onResume(); applyFullscreen() }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); applyFullscreen() }
    private fun applyFullscreen() {
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            window.insetsController?.let {
                it.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE)
        }
    }
}

// ---- Bố cục widget: lưới 12 x 6, app chính gửi qua mạng nhà ----
internal data class PanelWidget(val id: String, val x: Int, val y: Int, val w: Int, val h: Int, val visible: Boolean = true)

internal fun defaultLayout(): List<PanelWidget> = listOf(
    PanelWidget("temp", 0, 0, 6, 3),
    PanelWidget("clock", 6, 0, 6, 3),
    PanelWidget("humidity", 0, 3, 3, 3),
    PanelWidget("pressure", 3, 3, 3, 3),
    PanelWidget("rain", 6, 3, 3, 3),
    PanelWidget("battery", 9, 3, 3, 3)
)

internal fun parseLayout(json: String): List<PanelWidget> = try {
    val arr = JSONArray(json)
    (0 until arr.length()).map { i ->
        val o = arr.getJSONObject(i)
        PanelWidget(
            o.getString("id"),
            o.optInt("x").coerceIn(0, 11), o.optInt("y").coerceIn(0, 5),
            o.optInt("w", 3).coerceIn(1, 12), o.optInt("h", 2).coerceIn(1, 6),
            o.optBoolean("visible", true)
        )
    }.filter { it.id.isNotBlank() }
} catch (_: Exception) { defaultLayout() }

internal fun layoutJson(widgets: List<PanelWidget>): String {
    val arr = JSONArray()
    widgets.forEach { w ->
        arr.put(JSONObject().put("id", w.id).put("x", w.x).put("y", w.y)
            .put("w", w.w).put("h", w.h).put("visible", w.visible))
    }
    return arr.toString()
}

private suspend fun fetchStatus(): JSONObject = withContext(Dispatchers.IO) {
    val hosts = listOf("192.168.2.13", "lucngan-weather.local")
    var last: Exception? = null
    for (host in hosts) {
        try {
            val c = URL("http://$host/api/status").openConnection() as HttpURLConnection
            c.connectTimeout = 3000; c.readTimeout = 3000; c.instanceFollowRedirects = false
            try {
                check(c.responseCode == 200)
                return@withContext JSONObject(c.inputStream.bufferedReader().readText())
            } finally { c.disconnect() }
        } catch (e: Exception) { last = e }
    }
    throw last ?: Exception("no host")
}

private fun lunarDayMonth(): Pair<Int, Int> {
    val cal = android.icu.util.ChineseCalendar()
    return cal.get(android.icu.util.Calendar.DAY_OF_MONTH) to (cal.get(android.icu.util.Calendar.MONTH) + 1)
}

private fun holiday(d: Int, m: Int, ld: Int, lm: Int): Pair<String, Color>? = when {
    d == 22 && m == 12 -> "Ngày QĐND Việt Nam" to Color(0xFF15803D)
    d == 27 && m == 7 -> "Thương binh Liệt sĩ" to Color(0xFF15803D)
    d == 30 && m == 4 -> "Giải phóng 30/4" to Color(0xFF15803D)
    d == 8 && m == 3 -> "Quốc tế Phụ nữ" to Color(0xFFEC4899)
    d == 20 && m == 10 -> "Phụ nữ Việt Nam" to Color(0xFFEC4899)
    ld == 1 && lm == 1 -> "TẾT NGUYÊN ĐÁN" to Color(0xFFDC2626)
    ld in 2..3 && lm == 1 -> "Tết Nguyên đán" to Color(0xFFDC2626)
    ld == 10 && lm == 3 -> "Giỗ Tổ Hùng Vương" to Color(0xFF7C3AED)
    ld == 15 && lm == 8 -> "Tết Trung thu" to Color(0xFFF59E0B)
    ld == 23 && lm == 12 -> "Ông Công ông Táo" to Color(0xFF7C3AED)
    d == 1 && m == 1 -> "Tết Dương lịch" to Color(0xFFDC2626)
    d == 1 && m == 5 -> "Quốc tế Lao động" to Color(0xFF7C3AED)
    d == 2 && m == 9 -> "Quốc khánh 2/9" to Color(0xFFDC2626)
    d == 20 && m == 11 -> "Ngày Nhà giáo" to Color(0xFF7C3AED)
    d == 3 && m == 2 -> "Thành lập Đảng" to Color(0xFFDC2626)
    d == 26 && m == 3 -> "Thành lập Đoàn" to Color(0xFF2563EB)
    d == 19 && m == 5 -> "Sinh nhật Bác" to Color(0xFFDC2626)
    d == 1 && m == 6 -> "Quốc tế Thiếu nhi" to Color(0xFFEC4899)
    d == 25 && m == 12 -> "Giáng sinh" to Color(0xFF15803D)
    ld == 15 -> "Ngày rằm" to Color(0xFF7C3AED)
    ld == 1 -> "Mùng một" to Color(0xFF7C3AED)
    else -> null
}

private fun isDefaultHome(context: Context): Boolean = try {
    val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
    val info = context.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
    info?.activityInfo?.packageName == context.packageName
} catch (_: Exception) { false }

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ClientScreen(window: android.view.Window) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("panel", Context.MODE_PRIVATE) }
    // Mã ghép nối 6 số, tạo một lần, hiện trong bảng cài đặt để nhập vào app chính.
    val pairingCode = remember {
        prefs.getString("pairing_code", null) ?: run {
            val code = (100000..999999).random().toString()
            prefs.edit().putString("pairing_code", code).apply(); code
        }
    }
    var data by remember { mutableStateOf<JSONObject?>(null) }
    var connected by remember { mutableStateOf(false) }
    var updateUrl by remember { mutableStateOf<String?>(null) }
    var updateVer by remember { mutableStateOf("") }
    var updating by remember { mutableStateOf(false) }
    var tick by remember { mutableIntStateOf(0) }
    val layoutState = remember {
        mutableStateOf(prefs.getString("layout", null)?.let { parseLayout(it) } ?: defaultLayout())
    }
    val nightOverride = remember { mutableStateOf<Boolean?>(null) }
    var showSetup by remember { mutableStateOf(!prefs.getBoolean("setup_done", false)) }

    // Máy chủ nhỏ trong mạng nhà: app chính đọc/gửi bố cục tại cổng 8766.
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            try {
                ServerSocket(PANEL_PORT).use { server ->
                    while (isActive) {
                        val socket = try { server.accept() } catch (_: Exception) { break }
                        launch {
                            try {
                                socket.soTimeout = 5000
                                val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
                                val requestLine = reader.readLine() ?: return@launch
                                var contentLength = 0
                                var sentCode = ""
                                while (true) {
                                    val line = reader.readLine() ?: break
                                    if (line.isEmpty()) break
                                    if (line.lowercase().startsWith("content-length:"))
                                        contentLength = line.substringAfter(':').trim().toIntOrNull() ?: 0
                                    if (line.lowercase().startsWith("x-panel-code:"))
                                        sentCode = line.substringAfter(':').trim()
                                }
                                val body = if (contentLength > 0) {
                                    val buf = CharArray(contentLength.coerceAtMost(65536))
                                    var read = 0
                                    while (read < buf.size) {
                                        val n = reader.read(buf, read, buf.size - read)
                                        if (n < 0) break
                                        read += n
                                    }
                                    String(buf, 0, read)
                                } else ""
                                val parts = requestLine.split(" ")
                                val method = parts.getOrNull(0) ?: ""
                                val path = parts.getOrNull(1) ?: ""
                                var status = "200 OK"
                                val response: String = when {
                                    method == "GET" && path.startsWith("/panel") -> JSONObject()
                                        .put("app", "maynha-panel").put("version", CLIENT_VERSION)
                                        .put("layout", JSONArray(layoutJson(layoutState.value)))
                                        .put("night", nightOverride.value ?: JSONObject.NULL).toString()
                                    method == "POST" && sentCode != pairingCode -> {
                                        status = "401 Unauthorized"
                                        JSONObject().put("ok", false).put("error", "pairing").toString()
                                    }
                                    method == "POST" && path.startsWith("/panel/layout") -> {
                                        val widgets = parseLayout(JSONObject(body).getJSONArray("widgets").toString())
                                        withContext(Dispatchers.Main) { layoutState.value = widgets }
                                        prefs.edit().putString("layout", layoutJson(widgets)).apply()
                                        JSONObject().put("ok", true).toString()
                                    }
                                    method == "POST" && path.startsWith("/panel/command") -> {
                                        val cmd = JSONObject(body)
                                        if (cmd.has("night")) {
                                            val v = if (cmd.isNull("night")) null else cmd.optBoolean("night")
                                            withContext(Dispatchers.Main) { nightOverride.value = v }
                                        }
                                        JSONObject().put("ok", true).toString()
                                    }
                                    else -> { status = "404 Not Found"; JSONObject().put("ok", false).toString() }
                                }
                                val bytes = response.toByteArray(Charsets.UTF_8)
                                socket.getOutputStream().apply {
                                    write("HTTP/1.1 $status\r\nContent-Type: application/json; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                                    write(bytes); flush()
                                }
                            } catch (_: Exception) {
                            } finally { try { socket.close() } catch (_: Exception) {} }
                        }
                    }
                }
            } catch (_: Exception) { }
        }
    }

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            try {
                val conn = URL("https://api.github.com/repos/dungthuyit/may-nha-mi-client/releases/latest").openConnection() as HttpURLConnection
                conn.connectTimeout = 5000; conn.readTimeout = 5000
                conn.setRequestProperty("Accept", "application/vnd.github+json")
                if (conn.responseCode == 200) {
                    val json = JSONObject(conn.inputStream.bufferedReader().readText())
                    val tag = json.optString("tag_name").removePrefix("v")
                    fun parts(v: String) = v.split(".").map { it.toIntOrNull() ?: 0 }
                    val a = parts(tag); val b = parts(CLIENT_VERSION)
                    var newer = false
                    for (i in 0 until maxOf(a.size, b.size)) {
                        val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }
                        if (x != y) { newer = x > y; break }
                    }
                    if (newer) {
                        val assets = json.optJSONArray("assets")
                        if (assets != null) for (i in 0 until assets.length()) {
                            val asset = assets.getJSONObject(i)
                            if (asset.optString("name").endsWith(".apk")) {
                                updateUrl = asset.optString("browser_download_url")
                                updateVer = tag
                            }
                        }
                    }
                }
            } catch (_: Exception) { }
        }
    }
    LaunchedEffect(Unit) {
        while (isActive) {
            try { data = fetchStatus(); connected = true } catch (_: Exception) { connected = false }
            val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
            delay(if (h >= 22 || h < 5) 600_000L else 30_000L)
        }
    }
    LaunchedEffect(Unit) { while (isActive) { delay(1000); tick++ } }

    val scope = rememberCoroutineScope()
    val battery = remember(tick / 30) {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val pct = if (level >= 0 && scale > 0) level * 100 / scale else -1
        pct to (status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL)
    }
    val now = remember(tick) { Calendar.getInstance() }
    val (ld, lm) = remember(tick / 60) { lunarDayMonth() }
    val market = ld % 5 == 2
    val autoNight = now.get(Calendar.HOUR_OF_DAY) >= 22 || now.get(Calendar.HOUR_OF_DAY) < 5
    val night = nightOverride.value ?: autoNight
    val bg = when {
        night -> Brush.verticalGradient(listOf(Color.Black, Color.Black))
        market -> Brush.verticalGradient(listOf(Color(0xFFF6A08C), Color(0xFFFFF0D6)))
        else -> Brush.verticalGradient(listOf(Color(0xFFBFE3F2), Color(0xFFFFF3D6)))
    }
    val ink = if (night) Color.White else Color(0xFF3B2F63)
    LaunchedEffect(night) {
        val lp = window.attributes
        lp.screenBrightness = if (night) 0.1f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        window.attributes = lp
    }
    val sensor = data?.optJSONObject("sensor")
    val valid = connected && sensor?.optBoolean("ok") == true
    fun fmt(v: Double, digits: Int = 1) = if (v.isFinite()) String.format(Locale.US, "%.${digits}f", v) else "—"
    val temp = if (valid) fmt(sensor!!.optDouble("temperature_c", Double.NaN)) else "—"
    val hum = if (valid) fmt(sensor!!.optDouble("humidity_pct", Double.NaN), 0) else "—"
    val pressure = data?.optJSONObject("pressure")
    val hpa = if (connected && pressure?.optBoolean("ok") == true) fmt(pressure.optDouble("pressure_hpa", Double.NaN), 0) else "—"
    val comfort = data?.optJSONObject("comfort")?.optString("label", "") ?: ""
    val dew = data?.optJSONObject("comfort")?.optDouble("dew_point_c", Double.NaN) ?: Double.NaN
    val weather = data?.optJSONObject("weather")
    val rain = weather?.optJSONArray("hourly")?.optJSONObject(0)?.optInt("rain_probability_pct", -1) ?: -1
    val time = SimpleDateFormat("HH:mm", Locale.getDefault()).format(now.time)
    val date = SimpleDateFormat("EEEE · dd/MM/yyyy", Locale("vi", "VN")).format(now.time)
    val hol = holiday(now.get(Calendar.DAY_OF_MONTH), now.get(Calendar.MONTH) + 1, ld, lm)

    Box(Modifier.fillMaxSize().background(bg)) {
        BoxWithConstraints(Modifier.fillMaxSize().padding(14.dp)) {
            val cellW = maxWidth / 12
            val cellH = maxHeight / 6
            layoutState.value.filter { it.visible }.forEach { w ->
                val ox by animateDpAsState(cellW * w.x, tween(450), label = "ox-${w.id}")
                val oy by animateDpAsState(cellH * w.y, tween(450), label = "oy-${w.id}")
                val ow by animateDpAsState(cellW * w.w - 10.dp, tween(450), label = "ow-${w.id}")
                val oh by animateDpAsState(cellH * w.h - 10.dp, tween(450), label = "oh-${w.id}")
                Surface(
                    color = if (night) Color(0xFF1A1A1A) else Color.White.copy(alpha = 0.88f),
                    shape = RoundedCornerShape(20.dp),
                    modifier = Modifier.offset(x = ox + 5.dp, y = oy + 5.dp).size(ow, oh)
                ) {
                    Box(Modifier.fillMaxSize().padding(10.dp), contentAlignment = Alignment.Center) {
                        WidgetContent(w, ink, night, temp, comfort, time, date, ld, lm, hol,
                            hum, hpa, rain, battery, dew, connected)
                    }
                }
            }
        }
        // Chấm kết nối + lối vào cài đặt: nhấn giữ góc trên trái.
        Box(
            Modifier.align(Alignment.TopStart).size(56.dp)
                .combinedClickable(onClick = {}, onLongClick = { showSetup = true }),
            contentAlignment = Alignment.Center
        ) {
            Text(if (connected) "●" else "○", fontSize = 16.sp,
                color = if (connected) Color(0xFF22C55E) else Color(0xFFDC2626))
        }
        if (updateUrl != null) {
            Surface(color = Color(0xFFF97316), shape = RoundedCornerShape(14.dp),
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 10.dp).clickable {
                    if (!updating) {
                        updating = true
                        scope.launch {
                            try {
                                val file = withContext(Dispatchers.IO) {
                                    val f = File(context.cacheDir, "update.apk")
                                    val c = URL(updateUrl).openConnection() as HttpURLConnection
                                    c.instanceFollowRedirects = true
                                    c.inputStream.use { input -> f.outputStream().use { input.copyTo(it) } }
                                    f
                                }
                                val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
                                context.startActivity(Intent(Intent.ACTION_VIEW).apply {
                                    setDataAndType(uri, "application/vnd.android.package-archive")
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                                })
                            } catch (_: Exception) { }
                            updating = false
                        }
                    }
                }) {
                Text(if (updating) "Đang tải bản $updateVer…" else "Có bản mới $updateVer — bấm để cập nhật",
                    Modifier.padding(horizontal = 18.dp, vertical = 12.dp), fontSize = 18.sp, color = Color.White,
                    fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
            }
        }
        Surface(color = if (night) Color(0xFF1A1A1A) else Color.White.copy(alpha = 0.85f), shape = RoundedCornerShape(24.dp),
            modifier = Modifier.align(Alignment.BottomEnd).padding(14.dp)
                .clickable { nightOverride.value = !night }) {
            Text(if (night) "☀ Ngày" else "☾ Đêm", Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
                fontSize = 18.sp, color = ink, fontWeight = FontWeight.Bold)
        }
        if (showSetup) {
            val homeOk = remember(tick / 5) { isDefaultHome(context) }
            val installOk = remember(tick / 5) { context.packageManager.canRequestPackageInstalls() }
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.72f)), contentAlignment = Alignment.Center) {
                Surface(shape = RoundedCornerShape(24.dp), color = Color(0xFF1E1E28),
                    modifier = Modifier.widthIn(max = 560.dp).fillMaxHeight(0.96f).padding(12.dp)) {
                    Column(Modifier.padding(20.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Cài đặt màn hình phụ", fontSize = 26.sp, color = Color.White, fontWeight = FontWeight.Bold)
                        Text("Cấp một lần cho đủ: màn hình chính mặc định, quyền cài bản cập nhật. " +
                            "Mạng nhà và tự khởi động đã khai sẵn, không cần bấm thêm.",
                            fontSize = 16.sp, color = Color(0xFFCCCCDD))
                        Button(onClick = {
                            try { context.startActivity(Intent(Settings.ACTION_HOME_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                            catch (_: Exception) {
                                try { context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                                catch (_: Exception) { }
                            }
                        }, modifier = Modifier.fillMaxWidth()) {
                            Text(if (homeOk) "✓ Đã là màn hình chính" else "Đặt làm màn hình chính")
                        }
                        Button(onClick = {
                            try {
                                context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                    Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                            } catch (_: Exception) { }
                        }, modifier = Modifier.fillMaxWidth()) {
                            Text(if (installOk) "✓ Đã cho phép cài cập nhật" else "Cho phép cài bản cập nhật")
                        }
                        OutlinedButton(onClick = {
                            try { context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                            catch (_: Exception) { }
                        }, modifier = Modifier.fillMaxWidth()) { Text("Mở cài đặt máy") }
                        Button(onClick = {
                            prefs.edit().putBoolean("setup_done", true).apply(); showSetup = false
                        }, modifier = Modifier.fillMaxWidth()) { Text("Xong") }
                        Text("Mã ghép nối: $pairingCode", fontSize = 30.sp, color = Color(0xFFFFD54F),
                            fontWeight = FontWeight.Bold)
                        Text("Nhập mã này vào app chính, mục Màn hình phụ, một lần là xong. " +
                            "Không có mã thì máy khác trong mạng nhà không đổi được giao diện.",
                            fontSize = 15.sp, color = Color(0xFFCCCCDD))
                        Text("Muốn mở lại bảng này: nhấn giữ góc trên bên trái màn hình.",
                            fontSize = 14.sp, color = Color(0xFF9999AA))
                    }
                }
            }
        }
    }
}

@Composable
private fun WidgetContent(
    w: PanelWidget, ink: Color, night: Boolean, temp: String, comfort: String,
    time: String, date: String, ld: Int, lm: Int, hol: Pair<String, Color>?,
    hum: String, hpa: String, rain: Int, battery: Pair<Int, Boolean>,
    dew: Double, connected: Boolean
) {
    val big = when {
        w.w >= 6 && w.h >= 3 -> 96.sp
        w.w >= 4 -> 64.sp
        w.w >= 3 -> 44.sp
        else -> 32.sp
    }
    when (w.id) {
        "temp" -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("☁ Mây nhà Mi", fontSize = 16.sp, color = ink.copy(alpha = 0.7f), fontWeight = FontWeight.SemiBold)
            Text("$temp°", fontSize = big, color = ink, fontWeight = FontWeight.Bold)
            if (comfort.isNotEmpty()) Text(comfort, fontSize = 22.sp, color = ink)
        }
        "clock" -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(time, fontSize = big, color = ink, fontWeight = FontWeight.Bold)
            Text(date, fontSize = 20.sp, color = ink, textAlign = TextAlign.Center)
            Text("Âm lịch $ld/$lm", fontSize = 20.sp, color = ink.copy(alpha = 0.8f))
            if (hol != null) Text(hol.first, fontSize = 20.sp, color = hol.second, fontWeight = FontWeight.Bold)
        }
        "date" -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(date, fontSize = 26.sp, color = ink, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
            Text("Âm lịch $ld/$lm", fontSize = 22.sp, color = ink.copy(alpha = 0.8f))
        }
        "lunar" -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("ÂM LỊCH", fontSize = 15.sp, color = ink.copy(alpha = 0.7f), fontWeight = FontWeight.Bold)
            Text("$ld/$lm", fontSize = big, color = ink, fontWeight = FontWeight.Bold)
        }
        "holiday" -> Text(hol?.first ?: "Không có ngày lễ", fontSize = 26.sp,
            color = hol?.second ?: ink.copy(alpha = 0.7f), fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        "comfort" -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("CẢM GIÁC", fontSize = 15.sp, color = ink.copy(alpha = 0.7f), fontWeight = FontWeight.Bold)
            Text(comfort.ifEmpty { "—" }, fontSize = 34.sp, color = ink, fontWeight = FontWeight.Bold)
            if (dew.isFinite()) Text("Điểm sương ${String.format(Locale.US, "%.1f", dew)}°",
                fontSize = 18.sp, color = ink.copy(alpha = 0.8f))
        }
        "forecast" -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("DỰ BÁO MƯA", fontSize = 15.sp, color = ink.copy(alpha = 0.7f), fontWeight = FontWeight.Bold)
            Text(if (rain >= 0) "$rain%" else "—", fontSize = big, color = ink, fontWeight = FontWeight.Bold)
            Text("giờ tới", fontSize = 17.sp, color = ink.copy(alpha = 0.8f))
        }
        "battery" -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("PIN", fontSize = 15.sp, color = ink.copy(alpha = 0.7f), fontWeight = FontWeight.Bold)
            Text(if (battery.first >= 0) "${battery.first}%" else "—", fontSize = big,
                color = if (battery.first in 0..19 && !battery.second) Color(0xFFDC2626) else ink,
                fontWeight = FontWeight.Bold)
            Text(if (battery.second) "⚡ Đang sạc" else "Không sạc", fontSize = 17.sp, color = ink.copy(alpha = 0.8f))
        }
        else -> {
            val (label, value) = when (w.id) {
                "humidity" -> "ẨM" to "$hum%"
                "pressure" -> "ÁP SUẤT" to hpa
                "rain" -> "MƯA" to if (rain >= 0) "$rain%" else "—"
                else -> w.id.uppercase() to "—"
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(label, fontSize = 15.sp, color = ink.copy(alpha = 0.7f), fontWeight = FontWeight.Bold)
                Text(value, fontSize = big, color = ink, fontWeight = FontWeight.Bold)
                if (w.id == "pressure") Text("hPa", fontSize = 16.sp, color = ink.copy(alpha = 0.8f))
            }
        }
    }
}
