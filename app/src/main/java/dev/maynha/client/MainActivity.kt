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
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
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
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.URL
import java.text.SimpleDateFormat
import java.util.*
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal const val PANEL_PORT = 8766
internal const val CLIENT_VERSION = "0.5.4"

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        installCrashCapture()
        try { window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) } catch (_: Exception) { }
        applyFullscreen()
        // Lần mở trước bị crash thì hiện màn hình an toàn thay vì lặp vòng crash.
        val lastCrash = try {
            getSharedPreferences("panel", Context.MODE_PRIVATE).getString("last_crash", null)
        } catch (_: Exception) { null }
        if (lastCrash.isNullOrBlank()) {
            setContent { ClientScreen(window) }
        } else {
            setContent { CrashScreen(lastCrash) { recreate() } }
        }
    }
    override fun onResume() { super.onResume(); applyFullscreen() }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); applyFullscreen() }

    // Ghi lại lỗi crash (không chứa bí mật) để lần mở sau hiện lên chụp màn hình gửi đi.
    private fun installCrashCapture() {
        try {
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, error ->
                try {
                    val stamp = try {
                        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
                    } catch (_: Exception) { System.currentTimeMillis().toString() }
                    val text = buildString {
                        append("Phiên bản ").append(CLIENT_VERSION).append(" · ").append(stamp).append('\n')
                        append(error.javaClass.name).append(": ").append(error.message ?: "").append('\n')
                        error.stackTrace.take(12).forEach { append("  at ").append(it.toString()).append('\n') }
                        error.cause?.let { cause ->
                            append("Caused by: ").append(cause.javaClass.name)
                                .append(": ").append(cause.message ?: "").append('\n')
                            cause.stackTrace.take(6).forEach { append("  at ").append(it.toString()).append('\n') }
                        }
                    }
                    // commit() đồng bộ: apply() có thể chưa kịp ghi khi tiến trình chết.
                    getSharedPreferences("panel", Context.MODE_PRIVATE)
                        .edit().putString("last_crash", text).commit()
                } catch (_: Exception) { }
                if (previous != null) previous.uncaughtException(thread, error)
                else android.os.Process.killProcess(android.os.Process.myPid())
            }
        } catch (_: Exception) { }
    }

    private fun applyFullscreen() {
        try {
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
        } catch (_: Exception) { }
    }
}

// Màn hình an toàn sau crash: hiện lỗi để chụp gửi, mở lại bình thường hoặc xoá bố cục/cài đặt.
// Giữ nguyên mã ghép nối khi xoá.
@Composable
private fun CrashScreen(errorText: String, onRecreate: () -> Unit) {
    val context = LocalContext.current
    Box(Modifier.fillMaxSize().background(Color(0xFF101820)), contentAlignment = Alignment.Center) {
        Surface(shape = RoundedCornerShape(24.dp), color = Color(0xFF1E1E28),
            modifier = Modifier.widthIn(max = 640.dp).fillMaxHeight(0.96f).padding(12.dp)) {
            Column(Modifier.padding(20.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Mây nhà Mi vừa bị lỗi", fontSize = 26.sp, color = Color.White,
                    fontWeight = FontWeight.Bold)
                Text("Chụp màn hình này gửi đi để sửa đúng lỗi. Bấm một trong hai nút dưới để mở lại.",
                    fontSize = 16.sp, color = Color(0xFFCCCCDD))
                Text(errorText, fontSize = 13.sp, color = Color(0xFFFFD54F))
                Button(onClick = {
                    try {
                        context.getSharedPreferences("panel", Context.MODE_PRIVATE)
                            .edit().remove("last_crash").commit()
                    } catch (_: Exception) { }
                    onRecreate()
                }, modifier = Modifier.fillMaxWidth()) { Text("Mở lại bình thường") }
                OutlinedButton(onClick = {
                    try {
                        context.getSharedPreferences("panel", Context.MODE_PRIVATE).edit()
                            .remove("layout").remove("layout_v2").remove("setup_done")
                            .remove("last_crash").commit()
                    } catch (_: Exception) { }
                    onRecreate()
                }, modifier = Modifier.fillMaxWidth()) { Text("Xoá bố cục + cài đặt rồi mở") }
            }
        }
    }
}

// ---- Bố cục khối: lưới 12 x 6. App chính gửi qua mạng nhà, hoặc chỉnh ngay trên màn phụ. ----
internal data class PanelWidget(val id: String, val x: Int, val y: Int, val w: Int, val h: Int, val visible: Boolean = true)

internal fun defaultLayout(): List<PanelWidget> = listOf(
    PanelWidget("temp", 0, 0, 6, 3),
    PanelWidget("clock", 6, 0, 6, 3),
    PanelWidget("humidity", 0, 3, 3, 3),
    PanelWidget("battery", 3, 3, 3, 3),
    PanelWidget("holiday", 6, 3, 6, 3)
)

// Mẫu bố cục đúng demo đã duyệt.
internal val PRESETS: Map<String, List<PanelWidget>> = mapOf(
    "canbang" to defaultLayout(),
    "nhietdo" to listOf(
        PanelWidget("temp", 0, 0, 7, 4), PanelWidget("clock", 7, 0, 5, 4),
        PanelWidget("humidity", 0, 4, 3, 2), PanelWidget("battery", 3, 4, 2, 2),
        PanelWidget("holiday", 5, 4, 7, 2)
    ),
    "dongho" to listOf(
        PanelWidget("clock", 0, 0, 7, 4), PanelWidget("temp", 7, 0, 5, 4),
        PanelWidget("humidity", 0, 4, 4, 2), PanelWidget("battery", 4, 4, 3, 2),
        PanelWidget("holiday", 7, 4, 5, 2)
    ),
    "gon" to listOf(
        PanelWidget("temp", 0, 0, 6, 4), PanelWidget("clock", 6, 0, 6, 4),
        PanelWidget("humidity", 0, 4, 6, 2), PanelWidget("battery", 6, 4, 6, 2),
        PanelWidget("holiday", 6, 3, 6, 3, visible = false)
    )
)

internal fun widgetName(id: String): String = when (id) {
    "temp" -> "Nhiệt độ"; "clock" -> "Đồng hồ"; "humidity" -> "Độ ẩm"
    "battery" -> "Pin"; "holiday" -> "Ngày lễ"; "pressure" -> "Áp suất"
    "rain" -> "Mưa"; "date" -> "Ngày"; "lunar" -> "Âm lịch"
    "comfort" -> "Cảm giác"; "forecast" -> "Dự báo mưa"; else -> id
}

internal fun minW(id: String): Int = if (id == "temp" || id == "clock") 3 else 2
internal fun minH(id: String): Int = 2

internal fun overlaps(a: PanelWidget, b: PanelWidget): Boolean =
    a.x < b.x + b.w && b.x < a.x + a.w && a.y < b.y + b.h && b.y < a.y + a.h

// Đặt khối id vào rect mới; khối bên cạnh chồng lấn tự co lại nhường chỗ (như demo tryApply).
// Trả null nếu khối bên cạnh không co nổi nữa.
internal fun tryApply(base: List<PanelWidget>, id: String, rect: PanelWidget, axis: String): List<PanelWidget>? {
    if (rect.w < minW(id) || rect.h < minH(id)) return null
    if (rect.x < 0 || rect.y < 0 || rect.x + rect.w > 12 || rect.y + rect.h > 6) return null
    val next = base.map { if (it.id == id) rect.copy(visible = true) else it }.toMutableList()
    if (next.none { it.id == id }) next.add(rect.copy(visible = true))
    for (i in next.indices) {
        val o = next[i]
        if (o.id == id || !o.visible || !overlaps(rect, o)) continue
        val cands = listOf(
            "x" to o.copy(x = rect.x + rect.w, w = o.x + o.w - (rect.x + rect.w)),
            "x" to o.copy(w = rect.x - o.x),
            "y" to o.copy(y = rect.y + rect.h, h = o.y + o.h - (rect.y + rect.h)),
            "y" to o.copy(h = rect.y - o.y)
        )
        val best = cands.filter { (_, r) ->
            r.w >= minW(r.id) && r.h >= minH(r.id) && r.x >= 0 && r.y >= 0 &&
                r.x + r.w <= 12 && r.y + r.h <= 6 && !overlaps(rect, r)
        }.maxByOrNull { (ax, r) -> r.w * r.h + if (ax == axis) 0.5 else 0.0 }?.second
            ?: return null
        next[i] = best
    }
    return next
}

// Mức nội dung theo diện tích ô (demo tierOf): 0 chỉ số chính, 1 gọn, 2 đầy đủ, 3 thêm chi tiết.
internal fun tierOf(w: PanelWidget): Int {
    val area = w.w * w.h
    return when {
        area >= 18 && w.w >= 5 && w.h >= 3 -> 3
        (w.w >= 3 && w.h >= 3) || area >= 12 -> 2
        area >= 6 -> 1
        else -> 0
    }
}

internal fun parseLayout(json: String): List<PanelWidget> = try {
    val arr = JSONArray(json)
    val widgets = (0 until arr.length()).map { i ->
        val o = arr.getJSONObject(i)
        PanelWidget(
            o.getString("id"),
            o.optInt("x"), o.optInt("y"),
            o.optInt("w", 3), o.optInt("h", 2),
            o.optBoolean("visible", true)
        )
    }.filter { it.id.isNotBlank() }
    // Bố cục hỏng (trùng id, ngoài lưới 12x6, kích thước < 1) thì về mẫu mặc định, không crash.
    val valid = widgets.isNotEmpty() &&
        widgets.distinctBy { it.id }.size == widgets.size &&
        widgets.all {
            it.x >= 0 && it.y >= 0 && it.w >= 1 && it.h >= 1 &&
                it.x + it.w <= 12 && it.y + it.h <= 6
        }
    if (valid) widgets else defaultLayout()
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
            c.connectTimeout = 8000; c.readTimeout = 8000; c.instanceFollowRedirects = false
            try {
                check(c.responseCode == 200)
                return@withContext JSONObject(c.inputStream.bufferedReader().readText())
            } finally { c.disconnect() }
        } catch (e: Exception) { last = e }
    }
    throw last ?: Exception("no host")
}

private fun lunarDayMonth(): Pair<Int, Int> = try {
    val cal = android.icu.util.ChineseCalendar()
    cal.get(android.icu.util.Calendar.DAY_OF_MONTH) to (cal.get(android.icu.util.Calendar.MONTH) + 1)
} catch (_: Exception) { 1 to 1 }

private fun safeFormat(pattern: String, locale: Locale, date: Date, fallback: String): String = try {
    SimpleDateFormat(pattern, locale).format(date)
} catch (_: Exception) { fallback }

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

// Ngày lễ dương lịch sắp tới, cho chip phụ của khối Ngày lễ.
private fun nextHoliday(d: Int, m: Int): String {
    val list = listOf(
        1 to 1 to "Tết Dương lịch", 3 to 2 to "Thành lập Đảng", 8 to 3 to "Quốc tế Phụ nữ",
        26 to 3 to "Thành lập Đoàn", 30 to 4 to "Giải phóng 30/4", 1 to 5 to "Quốc tế Lao động",
        19 to 5 to "Sinh nhật Bác", 1 to 6 to "Quốc tế Thiếu nhi", 27 to 7 to "Thương binh Liệt sĩ",
        2 to 9 to "Quốc khánh 2/9", 20 to 10 to "Phụ nữ Việt Nam", 20 to 11 to "Ngày Nhà giáo",
        22 to 12 to "Ngày QĐND Việt Nam", 25 to 12 to "Giáng sinh"
    )
    val next = list.firstOrNull { (dm, _) -> dm.second > m || (dm.second == m && dm.first > d) }
        ?: list.first()
    return "Sắp tới: ${next.second} · %02d/%02d".format(next.first.first, next.first.second)
}

private fun isDefaultHome(context: Context): Boolean = try {
    val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
    val info = context.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
    info?.activityInfo?.packageName == context.packageName
} catch (_: Exception) { false }

private fun localIp(): String = try {
    NetworkInterface.getNetworkInterfaces().toList()
        .flatMap { it.inetAddresses.toList() }
        .firstOrNull { !it.isLoopbackAddress && it.hostAddress?.contains('.') == true }
        ?.hostAddress ?: "—"
} catch (_: Exception) { "—" }

// ---- Bảng màu demo: sky/amber/pink/green, thẻ kính mờ, đêm đen tuyệt đối ----
private object Pal {
    val sky = Color(0xFF0284C7); val amber = Color(0xFFF59E0B)
    val pink = Color(0xFFD94F70); val green = Color(0xFF2E9E7B)
    val ink = Color(0xFF0C2D48); val muted = Color(0xFF46657C)
    val nightInk = Color(0xFFF4F7FA); val nightMuted = Color(0xFF9DB2C4)
    fun accent(id: String, night: Boolean): Color = when (id) {
        "temp", "comfort" -> if (night) Color(0xFFF08CAE) else pink
        "humidity" -> if (night) Color(0xFF4CC9A6) else green
        "battery", "forecast", "rain" -> if (night) Color(0xFFFBBF24) else Color(0xFFB45309)
        "holiday" -> if (night) Color(0xFFFB923C) else Color(0xFFC2410C)
        else -> if (night) Color(0xFF38BDF8) else sky
    }
    fun tint(id: String): Color = when (id) {
        "temp", "comfort" -> Color(0xFFFFE4EC)
        "humidity" -> Color(0xFFD1F5E6)
        "battery", "forecast", "rain" -> Color(0xFFFEF0C7)
        "holiday" -> Color(0xFFFFEDD5)
        else -> Color(0xFFDBF2FE)
    }
}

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
        // Chuyển một lần từ bố cục cũ (áp suất/mưa, chưa có Ngày lễ) sang mẫu 5 khối mới.
        val saved = prefs.getString("layout", null)?.let { parseLayout(it) }
        val migrated = if (!prefs.getBoolean("layout_v2", false)) {
            prefs.edit().putBoolean("layout_v2", true).apply()
            if (saved != null && saved.none { it.id == "holiday" } &&
                saved.any { it.id == "pressure" || it.id == "rain" }) {
                prefs.edit().putString("layout", layoutJson(defaultLayout())).apply()
                defaultLayout()
            } else saved
        } else saved
        mutableStateOf(migrated ?: defaultLayout())
    }
    val nightOverride = remember { mutableStateOf<Boolean?>(null) }
    var showSetup by remember { mutableStateOf(!prefs.getBoolean("setup_done", false)) }
    var editing by remember { mutableStateOf(false) }
    var selectedId by remember { mutableStateOf("temp") }
    var editMsg by remember { mutableStateOf("") }

    fun applyLayout(widgets: List<PanelWidget>) {
        layoutState.value = widgets
        prefs.edit().putString("layout", layoutJson(widgets)).apply()
    }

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
                                val url = asset.optString("browser_download_url")
                                withContext(Dispatchers.Main) {
                                    updateUrl = url
                                    updateVer = tag
                                }
                            }
                        }
                    }
                }
            } catch (_: Exception) { }
        }
    }
    LaunchedEffect(Unit) {
        var fails = 0
        while (isActive) {
            try { data = fetchStatus(); connected = true; fails = 0 } catch (_: Exception) { if (++fails >= 3) connected = false }
            val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
            delay(if (h >= 22 || h < 5) 600_000L else 30_000L)
        }
    }
    LaunchedEffect(Unit) { while (isActive) { delay(1000); tick++ } }

    val scope = rememberCoroutineScope()
    val battery = remember(tick / 30) {
        try {
            val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
            val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
            val pct = if (level >= 0 && scale > 0) level * 100 / scale else -1
            pct to (status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL)
        } catch (_: Exception) { -1 to false }
    }
    val now = remember(tick) { Calendar.getInstance() }
    val (ld, lm) = remember(tick / 60) { lunarDayMonth() }
    val market = ld % 5 == 2
    val autoNight = now.get(Calendar.HOUR_OF_DAY) >= 22 || now.get(Calendar.HOUR_OF_DAY) < 5
    val night = nightOverride.value ?: autoNight
    // Nhật thực: một Animatable duy nhất lái mọi thứ (nền, sao, nút) cho mượt,
    // không hạt bay, không vòng lặp vẽ liên tục — máy cũ vẫn 60fps.
    val eclipseAnim = remember { Animatable(if (night) 1f else 0f) }
    LaunchedEffect(night) {
        eclipseAnim.animateTo(if (night) 1f else 0f,
            tween(durationMillis = 950, easing = FastOutSlowInEasing))
    }
    val eclipse = eclipseAnim.value
    // Khối đổi sang tông đêm giữa chừng, lúc bóng tối đang phủ mạnh nhất nên không thấy giật.
    val visualNight = eclipse > 0.5f
    val dayColors = if (market) listOf(Color(0xFFD92323), Color(0xFFD92323), Color(0xFFD92323))
        else listOf(Color(0xFFA8DCF7), Color(0xFFDFF3FE), Color(0xFFFEF3C7))
    val bg = Brush.linearGradient(dayColors.map { lerp(it, Color.Black, eclipse) })
    val ink = if (visualNight) Pal.nightInk else Pal.ink
    LaunchedEffect(night) {
        try {
            delay(450)
            val lp = window.attributes
            lp.screenBrightness = if (night) 0.1f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            window.attributes = lp
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { }
    }
    val sensor = data?.optJSONObject("sensor")
    val valid = connected && sensor?.optBoolean("ok") == true
    fun fmt(v: Double, digits: Int = 1) = if (v.isFinite()) String.format(Locale.US, "%.${digits}f", v) else "—"
    val temp = if (valid) fmt(sensor!!.optDouble("temperature_c", Double.NaN)) else "—"
    val humVal = if (valid) sensor!!.optDouble("humidity_pct", Double.NaN) else Double.NaN
    val hum = fmt(humVal, 0)
    val pressure = data?.optJSONObject("pressure")
    val hpaVal = if (connected && pressure?.optBoolean("ok") == true)
        pressure.optDouble("pressure_hpa", Double.NaN) else Double.NaN
    val hpa = fmt(hpaVal, 0)
    val comfort = data?.optJSONObject("comfort")?.optString("label", "") ?: ""
    val dew = data?.optJSONObject("comfort")?.optDouble("dew_point_c", Double.NaN) ?: Double.NaN
    val weather = data?.optJSONObject("weather")
    val rain = weather?.optJSONArray("hourly")?.optJSONObject(0)?.optInt("rain_probability_pct", -1) ?: -1
    val time = safeFormat("HH:mm", Locale.getDefault(), now.time, "--:--")
    val date = safeFormat("EEEE · dd/MM/yyyy", Locale("vi", "VN"), now.time, "")
        .replaceFirstChar { it.uppercase() }
    val dateShort = safeFormat("dd/MM/yyyy", Locale.getDefault(), now.time, "")
    val weekday = safeFormat("EEEE", Locale("vi", "VN"), now.time, "")
        .replaceFirstChar { it.uppercase() }
    val hol = holiday(now.get(Calendar.DAY_OF_MONTH), now.get(Calendar.MONTH) + 1, ld, lm)
    val nextHol = nextHoliday(now.get(Calendar.DAY_OF_MONTH), now.get(Calendar.MONTH) + 1)
    val density = LocalDensity.current

    Box(Modifier.fillMaxSize().background(bg)) {
        // Sao tĩnh hiện dần theo nhật thực, nằm sau các khối.
        val stars = remember {
            val rnd = kotlin.random.Random(42)
            List(90) { Triple(rnd.nextFloat(), rnd.nextFloat(), 0.8f + rnd.nextFloat() * 1.8f) }
        }
        if (eclipse > 0.02f) {
            Canvas(Modifier.fillMaxSize()) {
                stars.forEach { (fx, fy, r) ->
                    drawCircle(Color.White.copy(alpha = 0.75f * eclipse), r,
                        Offset(size.width * fx, size.height * fy))
                }
            }
        }
        // Ngày chợ (âm 2/7/12/17/22/27): nền đỏ, không chữ "ngày chợ",
        // nhưng các khối vẫn hiện rõ chữ trên thẻ sáng.
        run {
            BoxWithConstraints(Modifier.fillMaxSize().padding(10.dp)) {
                val cellW = maxWidth / 12
                val cellH = maxHeight / 6
                val cellWPx = with(density) { cellW.toPx() }
                val cellHPx = with(density) { cellH.toPx() }
                if (editing) {
                    Canvas(Modifier.fillMaxSize()) {
                        val line = if (visualNight) Color.White.copy(alpha = 0.10f)
                        else Pal.sky.copy(alpha = 0.16f)
                        for (i in 1 until 12) drawLine(line, Offset(size.width * i / 12, 0f),
                            Offset(size.width * i / 12, size.height), 1f)
                        for (i in 1 until 6) drawLine(line, Offset(0f, size.height * i / 6),
                            Offset(size.width, size.height * i / 6), 1f)
                    }
                }
                layoutState.value.filter { it.visible }.forEach { w -> key(w.id) {
                    PanelBlock(
                        w = w, cellW = cellW, cellH = cellH,
                        cellWPx = cellWPx, cellHPx = cellHPx,
                        editing = editing, selected = editing && w.id == selectedId,
                        night = visualNight, layout = layoutState.value,
                        onSelect = { selectedId = it },
                        onApply = { applyLayout(it) }
                    ) {
                        WidgetContent(w, visualNight, temp, comfort, time, date, dateShort, weekday,
                            ld, lm, hol, nextHol, hum, humVal, hpa, hpaVal, rain, battery,
                            dew, connected)
                    }
                } }
            }
        }
        // Chấm kết nối + lối vào cài đặt: nhấn giữ góc trên trái.
        Box(
            Modifier.align(Alignment.TopStart).size(56.dp)
                .combinedClickable(onClick = {}, onLongClick = { showSetup = true }),
            contentAlignment = Alignment.Center
        ) {
            Text(if (connected) "●" else "○", fontSize = 14.sp,
                color = if (connected) Color(0xFF22C55E)
                else if (market && !visualNight) Color.White else Color(0xFFDC2626))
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
        // Bóng tối lan từ nút nhật thực phủ dần cả màn, mạnh nhất ở giữa chuyển cảnh.
        if (eclipse > 0.01f && eclipse < 0.99f) {
            Canvas(Modifier.fillMaxSize()) {
                val cx = size.width - 58.dp.toPx()
                val cy = size.height - 36.dp.toPx()
                val maxR = kotlin.math.hypot(size.width, size.height)
                val veilAlpha = kotlin.math.sin(eclipse * Math.PI).toFloat() * 0.42f
                drawCircle(Color.Black.copy(alpha = veilAlpha),
                    radius = maxR * eclipse, center = Offset(cx, cy))
            }
        }
        if (!editing) {
            EclipseToggle(night = night, progress = eclipse,
                modifier = Modifier.align(Alignment.BottomEnd).padding(12.dp)) {
                nightOverride.value = !night
            }
        }
        if (editing) {
            val sel = layoutState.value.firstOrNull { it.id == selectedId }
            val hidden = layoutState.value.filter { !it.visible }
            Surface(
                color = if (visualNight) Color(0xFF101820) else Color.White.copy(alpha = 0.94f),
                shape = RoundedCornerShape(18.dp),
                shadowElevation = 10.dp,
                modifier = Modifier.align(Alignment.BottomCenter).padding(10.dp).fillMaxWidth()
            ) {
                Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text("Chỉnh khối", fontSize = 17.sp, fontWeight = FontWeight.ExtraBold, color = ink)
                        listOf("canbang" to "Cân bằng", "nhietdo" to "Nhiệt độ to",
                            "dongho" to "Đồng hồ to", "gon" to "Gọn 4 khối").forEach { (key, label) ->
                            OutlinedButton(onClick = {
                                val legacy = layoutState.value
                                    .filter { l -> PRESETS[key]!!.none { it.id == l.id } }
                                    .map { it.copy(visible = false) }
                                applyLayout(PRESETS[key]!! + legacy)
                                if (PRESETS[key]!!.firstOrNull { it.id == selectedId }?.visible != true)
                                    selectedId = "temp"
                                editMsg = "Mẫu $label"
                            }) { Text(label) }
                        }
                        Spacer(Modifier.weight(1f))
                        Button(onClick = { editing = false; editMsg = "" }) { Text("Xong") }
                    }
                    Row(Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        if (sel != null) {
                            Text("${widgetName(sel.id)} · ${sel.w}×${sel.h} ô",
                                fontSize = 16.sp, fontWeight = FontWeight.Bold, color = ink)
                            Text("Rộng", color = ink, fontWeight = FontWeight.Bold)
                            OutlinedButton(onClick = {
                                val cand = sel.copy(w = sel.w - 1)
                                tryApply(layoutState.value, sel.id, cand, "x")?.let { applyLayout(it) }
                            }, enabled = sel.w > minW(sel.id)) { Text("−") }
                            Text("${sel.w} ô", color = ink, fontWeight = FontWeight.Bold)
                            OutlinedButton(onClick = {
                                val tries = listOf(sel.copy(w = sel.w + 1), sel.copy(x = sel.x - 1, w = sel.w + 1))
                                val next = tries.firstNotNullOfOrNull {
                                    tryApply(layoutState.value, sel.id, it, "x")
                                }
                                if (next != null) applyLayout(next)
                                else editMsg = "Không lớn thêm được nữa — thu nhỏ hoặc ẩn khối khác trước nhé."
                            }) { Text("+") }
                            Text("Cao", color = ink, fontWeight = FontWeight.Bold)
                            OutlinedButton(onClick = {
                                val cand = sel.copy(h = sel.h - 1)
                                tryApply(layoutState.value, sel.id, cand, "y")?.let { applyLayout(it) }
                            }, enabled = sel.h > minH(sel.id)) { Text("−") }
                            Text("${sel.h} ô", color = ink, fontWeight = FontWeight.Bold)
                            OutlinedButton(onClick = {
                                val tries = listOf(sel.copy(h = sel.h + 1), sel.copy(y = sel.y - 1, h = sel.h + 1))
                                val next = tries.firstNotNullOfOrNull {
                                    tryApply(layoutState.value, sel.id, it, "y")
                                }
                                if (next != null) applyLayout(next)
                                else editMsg = "Không cao thêm được nữa — thu nhỏ hoặc ẩn khối khác trước nhé."
                            }) { Text("+") }
                            OutlinedButton(onClick = {
                                if (layoutState.value.count { it.visible } <= 1) {
                                    editMsg = "Giữ lại ít nhất một khối trên màn hình nhé."
                                } else {
                                    applyLayout(layoutState.value.map {
                                        if (it.id == sel.id) it.copy(visible = false) else it
                                    })
                                    selectedId = layoutState.value
                                        .firstOrNull { it.visible && it.id != sel.id }?.id ?: "temp"
                                    editMsg = "Đã ẩn khối ${widgetName(sel.id)}"
                                }
                            }) { Text("Ẩn khối này") }
                        }
                        hidden.forEach { h ->
                            OutlinedButton(onClick = {
                                // Tìm chỗ trống trước, không có thì chen vào hàng dưới, khối bên cạnh tự co.
                                val def = defaultLayout().firstOrNull { it.id == h.id }
                                val sizes = listOfNotNull(
                                    def?.let { it.w to it.h }, 6 to 2, 4 to 3, 4 to 2,
                                    minW(h.id) to minH(h.id)
                                ).filter { it.first >= minW(h.id) && it.second >= minH(h.id) }
                                var placed: List<PanelWidget>? = null
                                outer@ for ((sw, sh) in sizes) {
                                    for (yy in 0..6 - sh) for (xx in 0..12 - sw) {
                                        val cand = PanelWidget(h.id, xx, yy, sw, sh, true)
                                        val clash = layoutState.value.any {
                                            it.id != h.id && it.visible && overlaps(cand, it)
                                        }
                                        if (!clash) {
                                            placed = layoutState.value.map {
                                                if (it.id == h.id) cand else it
                                            }
                                            break@outer
                                        }
                                    }
                                }
                                if (placed == null) placed = tryApply(layoutState.value, h.id,
                                    PanelWidget(h.id, 3, 6 - minH(h.id), 6, minH(h.id), true), "y")
                                if (placed != null) { applyLayout(placed); selectedId = h.id }
                                else editMsg = "Không còn chỗ cho khối ${widgetName(h.id)} — thu nhỏ khối khác trước nhé."
                            }) { Text("Hiện ${widgetName(h.id)}") }
                        }
                    }
                    Text(
                        editMsg.ifEmpty { "Kéo khối để đổi vị trí, kéo góc dưới phải của khối đang chọn để đổi kích thước. Chữ tự phóng to lấp đầy ô." },
                        fontSize = 13.sp, color = if (visualNight) Pal.nightMuted else Pal.muted)
                }
            }
        }
        if (showSetup) {
            val homeOk = remember(tick / 5) { isDefaultHome(context) }
            val installOk = remember(tick / 5) { try { context.packageManager.canRequestPackageInstalls() } catch (_: Exception) { false } }
            val ip = remember { localIp() }
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.72f)), contentAlignment = Alignment.Center) {
                Surface(shape = RoundedCornerShape(24.dp), color = Color(0xFF1E1E28),
                    modifier = Modifier.widthIn(max = 560.dp).fillMaxHeight(0.96f).padding(12.dp)) {
                    Column(Modifier.padding(20.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Cài đặt màn hình phụ", fontSize = 26.sp, color = Color.White, fontWeight = FontWeight.Bold)
                        Text("Phiên bản $CLIENT_VERSION · Địa chỉ màn hình phụ: $ip:$PANEL_PORT",
                            fontSize = 15.sp, color = Color(0xFF9FD8F5))
                        Text("Cấp một lần cho đủ: màn hình chính mặc định, quyền cài bản cập nhật. " +
                            "Mạng nhà và tự khởi động đã khai sẵn, không cần bấm thêm.",
                            fontSize = 16.sp, color = Color(0xFFCCCCDD))
                        Button(onClick = {
                            prefs.edit().putBoolean("setup_done", true).apply()
                            showSetup = false; editing = true
                            if (layoutState.value.firstOrNull { it.id == selectedId }?.visible != true)
                                selectedId = layoutState.value.firstOrNull { it.visible }?.id ?: "temp"
                        }, modifier = Modifier.fillMaxWidth()) { Text("Chỉnh khối trên màn hình này") }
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
private fun PanelBlock(
    w: PanelWidget, cellW: Dp, cellH: Dp, cellWPx: Float, cellHPx: Float,
    editing: Boolean, selected: Boolean, night: Boolean,
    layout: List<PanelWidget>, onSelect: (String) -> Unit,
    onApply: (List<PanelWidget>) -> Unit, content: @Composable () -> Unit
) {
                    val spec = if (editing) snap<Dp>() else tween<Dp>(450)
                    val ox by animateDpAsState(cellW * w.x, spec, label = "ox-${w.id}")
                    val oy by animateDpAsState(cellH * w.y, spec, label = "oy-${w.id}")
                    val ow by animateDpAsState(cellW * w.w - 10.dp, spec, label = "ow-${w.id}")
                    val oh by animateDpAsState(cellH * w.h - 10.dp, spec, label = "oh-${w.id}")
                                    val latestLayout by rememberUpdatedState(layout)
                val latestOnSelect by rememberUpdatedState(onSelect)
                val latestOnApply by rememberUpdatedState(onApply)
                    var dragMod = Modifier.offset(x = ox + 5.dp, y = oy + 5.dp).size(ow, oh)
                    if (editing) {
                        dragMod = dragMod
                            .clickable { latestOnSelect(w.id) }
                            .pointerInput(w.id) {
                                var base: List<PanelWidget> = emptyList()
                                var orig: PanelWidget? = null
                                var resize = false
                                var totalX = 0f; var totalY = 0f
                                detectDragGestures(
                                    onDragStart = { offset ->
                                        latestOnSelect(w.id)
                                        base = latestLayout
                                        orig = base.firstOrNull { it.id == w.id }
                                        val gripPx = 64.dp.toPx()
                                        resize = offset.x > size.width - gripPx &&
                                            offset.y > size.height - gripPx
                                        totalX = 0f; totalY = 0f
                                    },
                                    onDrag = { change, dragAmount ->
                                        change.consume()
                                        val o = orig ?: return@detectDragGestures
                                        totalX += dragAmount.x; totalY += dragAmount.y
                                        val dx = (totalX / cellWPx).roundToInt()
                                        val dy = (totalY / cellHPx).roundToInt()
                                        val cand = if (resize) o.copy(
                                            w = (o.w + dx).coerceIn(minW(o.id), 12 - o.x),
                                            h = (o.h + dy).coerceIn(minH(o.id), 6 - o.y)
                                        ) else o.copy(
                                            x = (o.x + dx).coerceIn(0, 12 - o.w),
                                            y = (o.y + dy).coerceIn(0, 6 - o.h)
                                        )
                                        val axis = if (abs(dx) >= abs(dy)) "x" else "y"
                                        tryApply(base, o.id, cand, axis)?.let { latestOnApply(it) }
                                    }
                                )
                            }
                    }
                    Surface(
                        color = Color.Transparent,
                        shape = RoundedCornerShape(20.dp),
                        border = BorderStroke(1.dp, when {
                            selected -> Pal.sky
                            night -> Color.White.copy(alpha = 0.10f)
                            else -> Color.White.copy(alpha = 0.85f)
                        }),
                        shadowElevation = if (night) 0.dp else 6.dp,
                        modifier = dragMod
                    ) {
                        Box(
                            Modifier.fillMaxSize()
                                .background(
                                    if (night) Brush.verticalGradient(
                                        listOf(Color.White.copy(alpha = 0.065f),
                                            Color.White.copy(alpha = 0.065f)))
                                    else Brush.linearGradient(
                                        listOf(Pal.tint(w.id).copy(alpha = 0.82f),
                                            Color.White.copy(alpha = 0.58f)))
                                )
                        ) {
                            content()
                            if (selected) {
                                Box(
                                    Modifier.align(Alignment.BottomEnd).padding(5.dp).size(30.dp)
                                        .clip(RoundedCornerShape(9.dp)).background(Pal.sky),
                                    contentAlignment = Alignment.Center
                                ) { Text("⤢", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold) }
                                Surface(color = Pal.sky, shape = RoundedCornerShape(999.dp),
                                    modifier = Modifier.align(Alignment.BottomStart).padding(7.dp)) {
                                    Text("${widgetName(w.id)} · ${w.w}×${w.h}",
                                        Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                                        color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
}

// Nội dung tự lấp đầy ô: mức theo diện tích, cỡ chữ theo demo (HF chiều cao / WF chiều rộng),
// dòng phụ + chip + thanh mức tự hiện/ẩn theo mức, không tràn chữ.
@Composable
private fun WidgetContent(
    w: PanelWidget, night: Boolean, temp: String, comfort: String,
    time: String, date: String, dateShort: String, weekday: String,
    ld: Int, lm: Int, hol: Pair<String, Color>?, nextHol: String,
    hum: String, humVal: Double, hpa: String, hpaVal: Double, rain: Int,
    battery: Pair<Int, Boolean>, dew: Double, connected: Boolean
) {
    val tier = tierOf(w)
    val ink = if (night) Pal.nightInk else Pal.ink
    val muted = if (night) Pal.nightMuted else Pal.muted
    val accent = Pal.accent(w.id, night)
    val hf = when (w.id) {
        "temp", "clock" -> floatArrayOf(.56f, .44f, .41f, .35f)
        "humidity", "battery" -> floatArrayOf(.54f, .38f, .37f, .39f)
        "holiday", "comfort" -> floatArrayOf(.36f, .32f, .28f, .25f)
        else -> floatArrayOf(.52f, .40f, .38f, .36f)
    }
    val wf = when (w.id) {
        "temp" -> 3.55f; "clock" -> 3.3f; "humidity", "battery", "rain", "forecast" -> 2.25f
        "holiday" -> 7.2f; "comfort" -> 5.2f; "date" -> 6.0f; "lunar" -> 2.7f
        "pressure" -> 3.6f; else -> 3.4f
    }
    val centered = w.id !in listOf("temp", "clock") || w.h >= w.w * 1.05f
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val widthDp = maxWidth.value
        val heightDp = maxHeight.value
        var big = min(widthDp / wf, heightDp * hf[tier])
        if (w.id == "holiday" && w.w.toFloat() / w.h >= 2.5f)
            big = min(widthDp / 10.5f, heightDp * 0.40f)
        if ((w.id == "holiday" || w.id == "comfort") && w.w.toFloat() / w.h < 2.5f)
            big *= 0.78f
        big = max(13f, big)
        val labelSp = (big * 0.19f).coerceIn(9f, 20f).sp
        val subSp = (big * 0.235f).coerceIn(10f, 22f).sp
        val pad = (min(widthDp, heightDp) * 0.065f).coerceIn(5f, 24f).dp
        val gap = (heightDp * 0.028f).coerceIn(2f, 13f).dp
        val align = if (centered) Alignment.CenterHorizontally else Alignment.Start
        val textAlign = if (centered) TextAlign.Center else TextAlign.Start

        @Composable
        fun Head(icon: String, label: String, chip: String? = null) {
            Row(verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = if (centered) Arrangement.Center else Arrangement.Start,
                modifier = Modifier.fillMaxWidth()) {
                Text("$icon ${label.uppercase()}", fontSize = labelSp, color = accent,
                    fontWeight = FontWeight.ExtraBold, maxLines = 1, softWrap = false)
                if (chip != null && tier >= 2) {
                    Spacer(Modifier.weight(1f))
                    Surface(color = accent.copy(alpha = if (night) 0.24f else 0.15f),
                        shape = RoundedCornerShape(999.dp)) {
                        Text(chip, Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                            fontSize = labelSp, color = accent, fontWeight = FontWeight.ExtraBold,
                            maxLines = 1, softWrap = false)
                    }
                }
            }
        }
        @Composable
        fun Big(value: String, unit: String = "", color: Color = ink, wrap: Boolean = false) {
            Text(
                buildAnnotatedString {
                    append(value)
                    if (unit.isNotEmpty()) withStyle(
                        SpanStyle(fontSize = (big * 0.52f).sp, color = accent, fontWeight = FontWeight.ExtraBold)
                    ) { append(unit) }
                },
                fontSize = big.sp, lineHeight = (big * if (wrap) 1.14f else 1.04f).sp,
                color = color, fontWeight = FontWeight.ExtraBold, textAlign = textAlign,
                maxLines = if (wrap) 3 else 1, softWrap = wrap,
                overflow = TextOverflow.Ellipsis
            )
        }
        @Composable
        fun Sub(text: String, minTier: Int) {
            if (tier >= minTier) Text(text, fontSize = subSp, color = muted,
                fontWeight = FontWeight.SemiBold, textAlign = textAlign,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        @Composable
        fun Pills(minTier: Int, pills: List<String>) {
            if (tier >= minTier && pills.isNotEmpty()) Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp,
                    if (centered) Alignment.CenterHorizontally else Alignment.Start),
                modifier = Modifier.fillMaxWidth()
            ) {
                pills.forEach { p ->
                    Surface(color = accent.copy(alpha = if (night) 0.22f else 0.14f),
                        shape = RoundedCornerShape(999.dp)) {
                        Text(p, Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            fontSize = labelSp, color = accent, fontWeight = FontWeight.ExtraBold,
                            maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        @Composable
        fun Meter(fraction: Float, minTier: Int) {
            if (tier >= minTier) Box(
                Modifier.fillMaxWidth()
                    .height((big * 0.11f).coerceIn(5f, 11f).dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(if (night) Color.White.copy(alpha = 0.14f) else ink.copy(alpha = 0.13f))
            ) {
                Box(Modifier.fillMaxHeight()
                    .fillMaxWidth(fraction.coerceIn(0f, 1f))
                    .clip(RoundedCornerShape(999.dp))
                    .background(Brush.horizontalGradient(listOf(accent.copy(alpha = 0.65f), accent))))
            }
        }

        Column(
            Modifier.fillMaxSize().padding(pad),
            verticalArrangement = Arrangement.spacedBy(gap, Alignment.CenterVertically),
            horizontalAlignment = align
        ) {
            when (w.id) {
                "temp" -> {
                    Head("🌡", "Nhiệt độ", comfort.ifEmpty { null })
                    Big(temp, "°C")
                    Sub(when {
                        !connected -> "Mất kết nối trạm đo"
                        comfort.isNotEmpty() -> "$comfort · đo ngoài cửa"
                        else -> "Đo ngoài cửa"
                    }, 1)
                    Pills(3, listOfNotNull(
                        if (rain >= 0) "Mưa $rain%" else null,
                        if (dew.isFinite()) "Điểm sương ${String.format(Locale.US, "%.1f", dew)}°" else null
                    ))
                }
                "clock" -> {
                    Head("🕐", "Đồng hồ")
                    Big(time)
                    Sub(date, 1)
                    Pills(2, listOf("Âm lịch $ld/$lm"))
                }
                "humidity" -> {
                    Head("💧", "Độ ẩm")
                    Big(hum, "%")
                    Meter(if (humVal.isFinite()) (humVal / 100).toFloat() else 0f, 1)
                    Sub(when {
                        !humVal.isFinite() -> "Chờ cảm biến"
                        humVal < 50 -> "Khô ráo, dễ chịu"
                        humVal <= 65 -> "Dễ chịu"
                        else -> "Ẩm, nên thông gió"
                    }, 2)
                    if (tier >= 3) Row(Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Khô", fontSize = labelSp, color = muted, fontWeight = FontWeight.Bold)
                        Text("Ẩm", fontSize = labelSp, color = muted, fontWeight = FontWeight.Bold)
                    }
                }
                "battery" -> {
                    val low = battery.first in 0..19 && !battery.second
                    Head("🔋", "Pin")
                    Big(if (battery.first >= 0) "${battery.first}" else "—", "%",
                        color = if (low) Color(0xFFDC2626) else ink)
                    Meter(if (battery.first >= 0) battery.first / 100f else 0f, 1)
                    Sub(if (battery.second) "Đang sạc" else "Pin màn hình phụ", 2)
                    Pills(3, listOf(when {
                        battery.second -> "⚡ Đang sạc"
                        low -> "Pin yếu, cắm sạc nhé"
                        else -> "Mức pin tốt"
                    }))
                }
                "holiday" -> {
                    Head("🚩", "Ngày lễ")
                    Big(hol?.first ?: "Không có ngày lễ",
                        color = hol?.second ?: ink, wrap = true)
                    Sub(if (hol != null) "$weekday · Âm lịch $ld/$lm" else "Hôm nay là ngày thường", 2)
                    Pills(3, listOf(if (hol != null) "Âm lịch $ld/$lm" else nextHol))
                }
                "pressure" -> {
                    Head("🧭", "Áp suất")
                    Big(hpa, " hPa")
                    Meter(if (hpaVal.isFinite()) ((hpaVal - 950) / 100).toFloat() else 0f, 1)
                    Sub("Áp suất khí quyển", 2)
                }
                "rain", "forecast" -> {
                    Head("🌧", if (w.id == "rain") "Mưa" else "Dự báo mưa")
                    Big(if (rain >= 0) "$rain" else "—", "%")
                    Meter(if (rain >= 0) rain / 100f else 0f, 1)
                    Sub("Khả năng mưa giờ tới", 2)
                }
                "date" -> {
                    Head("📅", "Ngày")
                    Big(dateShort)
                    Sub(weekday, 1)
                    Pills(2, listOf("Âm lịch $ld/$lm"))
                }
                "lunar" -> {
                    Head("🌙", "Âm lịch")
                    Big("$ld/$lm")
                    Sub(weekday, 1)
                    Pills(2, listOf(dateShort))
                }
                "comfort" -> {
                    Head("🍃", "Cảm giác")
                    Big(comfort.ifEmpty { "—" }, wrap = true)
                    Sub(if (dew.isFinite())
                        "Điểm sương ${String.format(Locale.US, "%.1f", dew)}°" else "Chờ cảm biến", 1)
                    Pills(3, listOf("$temp°C · Ẩm $hum%"))
                }
                else -> {
                    Head("•", widgetName(w.id))
                    Big("—")
                }
            }
        }
    }
}


// Nút Ngày/Đêm kiểu nhật thực: mặt trăng trượt sang che mặt trời, vành corona sáng dần.
// Vẽ bằng Canvas theo một tiến trình duy nhất nên nhẹ và mượt trên máy cũ.
@Composable
internal fun EclipseToggle(night: Boolean, progress: Float, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(modifier.size(width = 118.dp, height = 48.dp).clickable { onClick() }) {
        Canvas(Modifier.fillMaxSize()) {
            val track = lerp(Color(0xFF7DD3FC), Color(0xFF0B1220), progress)
            drawRoundRect(track, cornerRadius = androidx.compose.ui.geometry.CornerRadius(size.height / 2))
            drawRoundRect(Color.White.copy(alpha = 0.55f - 0.35f * progress),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(size.height / 2),
                style = Stroke(width = 1.2f))
            val cy = size.height / 2
            val sunX = size.width - cy
            val sunR = cy - 7f
            // Quầng sáng mặt trời, dịu dần khi bị che.
            drawCircle(
                Brush.radialGradient(
                    listOf(Color(0xFFFDE68A).copy(alpha = 0.85f - 0.45f * progress),
                        Color.Transparent),
                    center = Offset(sunX, cy), radius = sunR * 2.1f),
                radius = sunR * 2.1f, center = Offset(sunX, cy))
            drawCircle(Color(0xFFFBBF24), sunR, Offset(sunX, cy))
            drawCircle(Color(0xFFF59E0B), sunR, Offset(sunX, cy), style = Stroke(width = 2f))
            // Mặt trăng trượt từ trái sang che mặt trời.
            val moonX = cy + (sunX - cy) * progress
            if (progress > 0.02f) {
                // Vành corona quanh mặt trăng khi che gần hết.
                drawCircle(Color(0xFFFDE68A).copy(alpha = 0.9f * progress),
                    sunR + 3.5f, Offset(moonX, cy), style = Stroke(width = 2.6f))
                drawCircle(lerp(Color(0xFFCBD5E1), Color(0xFF020617), progress),
                    sunR, Offset(moonX, cy))
            } else {
                // Ban ngày: mặt trăng xám nhỏ nằm đầu trái.
                drawCircle(Color(0xFFE2E8F0), sunR * 0.72f, Offset(cy, cy))
                drawCircle(Color(0xFF94A3B8), sunR * 0.16f, Offset(cy - sunR * 0.25f, cy - sunR * 0.2f))
                drawCircle(Color(0xFF94A3B8), sunR * 0.12f, Offset(cy + sunR * 0.3f, cy + sunR * 0.28f))
            }
        }
        Text(if (night) "Ngày" else "Đêm",
            Modifier.align(Alignment.Center).padding(end = 18.dp),
            fontSize = 14.sp, fontWeight = FontWeight.Bold,
            color = lerp(Color(0xFF075985), Color(0xFFFDE68A), progress))
    }
}
