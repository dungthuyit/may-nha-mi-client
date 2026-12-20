package dev.maynha.client

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.content.Intent as AndroidIntent
import android.net.Uri
import android.os.Bundle
import androidx.core.content.FileProvider
import java.io.File
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.*

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            window.insetsController?.let {
                it.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE)
        }
        setContent { ClientScreen(window) }
    }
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
    (d == 8 && m == 3) -> "Quốc tế Phụ nữ" to Color(0xFFEC4899)
    (d == 20 && m == 10) -> "Phụ nữ Việt Nam" to Color(0xFFEC4899)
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

@Composable
private fun ClientScreen(window: android.view.Window) {
    var data by remember { mutableStateOf<JSONObject?>(null) }
    var connected by remember { mutableStateOf(false) }
    var updateUrl by remember { mutableStateOf<String?>(null) }
    var updateVer by remember { mutableStateOf("") }
    var updating by remember { mutableStateOf(false) }
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            try {
                val conn = URL("https://api.github.com/repos/dungthuyit/may-nha-mi-client/releases/latest").openConnection() as HttpURLConnection
                conn.connectTimeout = 5000; conn.readTimeout = 5000
                conn.setRequestProperty("Accept", "application/vnd.github+json")
                if (conn.responseCode == 200) {
                    val json = JSONObject(conn.inputStream.bufferedReader().readText())
                    val tag = json.optString("tag_name").removePrefix("v")
                    val cur = "0.3.2"
                    fun parts(v: String) = v.split(".").map { it.toIntOrNull() ?: 0 }
                    val a = parts(tag); val b = parts(cur)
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
            } catch (e: Exception) { }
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

    val context = LocalContext.current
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
    var nightOverride by remember { mutableStateOf<Boolean?>(null) }
    val autoNight = now.get(Calendar.HOUR_OF_DAY) >= 22 || now.get(Calendar.HOUR_OF_DAY) < 5
    val night = nightOverride ?: autoNight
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
    val weather = data?.optJSONObject("weather")
    val rain = weather?.optJSONArray("hourly")?.optJSONObject(0)?.optInt("rain_probability_pct", -1) ?: -1
    val time = SimpleDateFormat("HH:mm", Locale.getDefault()).format(now.time)
    val date = SimpleDateFormat("EEEE · dd/MM/yyyy", Locale("vi", "VN")).format(now.time)
    val hol = holiday(now.get(Calendar.DAY_OF_MONTH), now.get(Calendar.MONTH) + 1, ld, lm)

    Box(Modifier.fillMaxSize().background(bg).padding(24.dp)) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("☁ Mây nhà Mi", fontSize = 20.sp, color = ink, fontWeight = FontWeight.SemiBold)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (battery.first >= 0) Text(
                        (if (battery.second) "⚡" else "🔋") + " ${battery.first}%",
                        fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
                        color = if (battery.first < 20 && !battery.second) Color(0xFFDC2626) else ink
                    )
                    Text(if (connected) "●" else "○", fontSize = 20.sp, color = if (connected) Color(0xFF22C55E) else Color(0xFFDC2626))
                }
            }
            if (updateUrl != null) {
                Surface(color = Color(0xFFF97316), shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth().padding(top = 10.dp).clickable {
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
                                    context.startActivity(AndroidIntent(AndroidIntent.ACTION_VIEW).apply {
                                        setDataAndType(uri, "application/vnd.android.package-archive")
                                        addFlags(AndroidIntent.FLAG_GRANT_READ_URI_PERMISSION or AndroidIntent.FLAG_ACTIVITY_NEW_TASK)
                                    })
                                } catch (e: Exception) { }
                                updating = false
                            }
                        }
                    }) {
                    Text(if (updating) "Đang tải bản $updateVer…" else "Có bản mới $updateVer — bấm để cập nhật",
                        Modifier.padding(12.dp), fontSize = 18.sp, color = Color.White,
                        fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                }
            }
            Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1.15f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("$temp°", fontSize = 110.sp, color = ink, fontWeight = FontWeight.Bold)
                    if (comfort.isNotEmpty()) Text(comfort, fontSize = 24.sp, color = ink)
                    Spacer(Modifier.height(20.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Tile("Ẩm", "$hum%", ink, night)
                        Tile("hPa", hpa, ink, night)
                        Tile("Mưa", if (rain >= 0) "$rain%" else "—", ink, night)
                    }
                }
                Box(Modifier.width(2.dp).fillMaxHeight(0.8f).background(if (night) Color(0xFF333333) else Color.White))
                Column(Modifier.weight(1f).padding(start = 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(time, fontSize = 72.sp, color = ink, fontWeight = FontWeight.Bold)
                    Text(date, fontSize = 22.sp, color = ink, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(18.dp))
                    Surface(color = if (night) Color(0xFF1A1A1A) else Color.White, shape = RoundedCornerShape(20.dp)) {
                        Text("Âm lịch $ld/$lm", Modifier.padding(horizontal = 28.dp, vertical = 12.dp), fontSize = 26.sp, color = ink)
                    }
                    if (hol != null) {
                        Spacer(Modifier.height(18.dp))
                        Text(hol.first, fontSize = 24.sp, color = hol.second, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                    }
                }
            }
        }
        Surface(color = if (night) Color(0xFF1A1A1A) else Color.White.copy(alpha = 0.85f), shape = RoundedCornerShape(24.dp),
            modifier = Modifier.align(Alignment.BottomEnd).clickable { nightOverride = !night }) {
            Text(if (night) "☀ Ngày" else "☾ Đêm", Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
                fontSize = 18.sp, color = ink, fontWeight = FontWeight.Bold)
        }
    }
}
@Composable
private fun Tile(label: String, value: String, ink: Color, night: Boolean) {
    Surface(color = if (night) Color(0xFF1A1A1A) else Color.White, shape = RoundedCornerShape(18.dp)) {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(label, fontSize = 15.sp, color = ink.copy(alpha = 0.7f))
            Text(value, fontSize = 26.sp, color = ink, fontWeight = FontWeight.Bold)
        }
    }
}
