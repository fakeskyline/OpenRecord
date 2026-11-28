package app.openrecord

import android.Manifest
import android.app.Activity
import android.content.*
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.material3.LocalTextStyle
import androidx.core.content.ContextCompat
import app.openrecord.recording.RecordingService

private val Artegra = FontFamily.SansSerif
private val Bg = Color(0xFF1D1D1D)
private val SurfaceGray = Color(0xFF292929)
private val Raised = Color(0xFF333333)
private val Line = Color(0xFF414141)
private val TextMain = Color(0xFFE8E8E8)
private val TextMuted = Color(0xFF9A9A9A)
private val Accent = Color(0xFFD7D7D7)

class MainActivity : ComponentActivity() {
    private val projectionLauncher by lazy {
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK && result.data != null) {
                val prefs = getSharedPreferences("openrecord", MODE_PRIVATE)
                val mode = prefs.getString("audio", "MIC") ?: "MIC"
                val service = Intent(this, RecordingService::class.java).apply {
                    action = RecordingService.START
                    putExtra("result", result.resultCode)
                    putExtra("data", result.data)
                    putExtra("resolution", prefs.getString("resolution", "1080p"))
                    putExtra("fps", prefs.getInt("fps", 30))
                    putExtra("bitrate", prefs.getInt("bitrate", 8000000))
                    putExtra("audioMode", mode)
                }
                try {
                    ContextCompat.startForegroundService(this, service)
                } catch (e: Exception) {
                    android.widget.Toast.makeText(this, "Не удалось запустить запись: ${e.message}", android.widget.Toast.LENGTH_LONG).show()
                }
            }
        }
    }
    private val audioPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) openProjection()
        else android.widget.Toast.makeText(this, "Для выбранного источника звука нужно разрешение на запись аудио.", android.widget.Toast.LENGTH_LONG).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { OpenRecordUi { startCapture() } }
    }

    private fun startCapture() {
        val mode = getSharedPreferences("openrecord", MODE_PRIVATE).getString("audio", "MIC") ?: "MIC"
        if (mode != "NONE" && ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            audioPermission.launch(Manifest.permission.RECORD_AUDIO)
        } else openProjection()
    }

    private fun openProjection() {
        projectionLauncher.launch((getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager).createScreenCaptureIntent())
    }
}

@Composable
private fun OpenRecordUi(onStart: () -> Unit) {
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("openrecord", Context.MODE_PRIVATE) }
    var tab by remember { mutableIntStateOf(0) }
    var state by remember { mutableStateOf("IDLE") }
    var error by remember { mutableStateOf<String?>(null) }
    var res by remember { mutableStateOf(prefs.getString("resolution", "1080p") ?: "1080p") }
    var fps by remember { mutableIntStateOf(prefs.getInt("fps", 30)) }
    var bitrate by remember { mutableIntStateOf(prefs.getInt("bitrate", 8000000) / 1000000) }
    var audio by remember { mutableStateOf(prefs.getString("audio", "MIC") ?: "MIC") }
    var videos by remember { mutableStateOf(emptyList<Uri>()) }

    DisposableEffect(Unit) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                state = intent?.getStringExtra("state") ?: "IDLE"
                error = intent?.getStringExtra("message")
                error?.let { android.widget.Toast.makeText(ctx, it, android.widget.Toast.LENGTH_LONG).show() }
            }
        }
        val filter = IntentFilter(RecordingService.STATUS)
        if (Build.VERSION.SDK_INT >= 33) ctx.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else @Suppress("DEPRECATION") ctx.registerReceiver(receiver, filter)
        onDispose { runCatching { ctx.unregisterReceiver(receiver) } }
    }

    LaunchedEffect(tab) {
        if (tab == 1) {
            val list = mutableListOf<Uri>()
            ctx.contentResolver.query(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.Video.Media._ID),
                if (Build.VERSION.SDK_INT >= 29) "${MediaStore.Video.Media.RELATIVE_PATH}=?" else null,
                if (Build.VERSION.SDK_INT >= 29) arrayOf("Movies/OpenRecord/") else null,
                "${MediaStore.Video.Media.DATE_ADDED} DESC"
            )?.use { cursor ->
                while (cursor.moveToNext()) list.add(Uri.withAppendedPath(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cursor.getLong(0).toString()))
            }
            videos = list
        }
    }

    MaterialTheme(colorScheme = darkColorScheme(
        primary = Accent, background = Bg, surface = SurfaceGray,
        onBackground = TextMain, onSurface = TextMain, secondary = TextMuted
    )) {
        CompositionLocalProvider(LocalTextStyle provides TextStyle(fontFamily = Artegra, color = TextMain)) {
            Column(Modifier.fillMaxSize().background(Bg)) {
                when (tab) {
                    0 -> {
                        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Spacer(Modifier.height(34.dp))
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text("ЗАПИСЬ", fontSize = 12.sp, color = TextMuted, letterSpacing = 1.5.sp)
                                Spacer(Modifier.weight(1f))
                                Text(when (state) { "RECORDING" -> "● REC"; "PAUSED" -> "ПАУЗА"; "PREPARING" -> "ПОДГОТОВКА"; "SAVING" -> "СОХРАНЕНИЕ"; else -> "ГОТОВО" }, color = if (state == "RECORDING") TextMain else TextMuted, fontSize = 12.sp)
                            }
                            Spacer(Modifier.height(28.dp))
                            Box(
                                Modifier.size(136.dp).clip(CircleShape).background(Raised),
                                contentAlignment = Alignment.Center
                            ) {
                                Box(Modifier.size(58.dp).clip(CircleShape).background(if (state == "RECORDING") TextMain else Color(0xFFBEBEBE)))
                            }
                            Spacer(Modifier.height(30.dp))
                            Text(when (state) { "RECORDING" -> "Идёт запись"; "PAUSED" -> "Запись на паузе"; "PREPARING" -> "Подготовка"; "SAVING" -> "Сохранение"; else -> "Запись экрана" }, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.height(8.dp))
                            Text(when (state) { "RECORDING" -> "Экран записывается"; "PAUSED" -> "Запись на паузе"; "PREPARING" -> "Проверяем кодировщик и готовим файл"; "SAVING" -> "Закрываем MP4-файл"; else -> "Выбери источник звука и нажми запись" }, color = TextMuted, fontSize = 14.sp)
                            Spacer(Modifier.height(34.dp))
                            if (state == "RECORDING" || state == "PAUSED") {
                                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    SmallButton(if (state == "PAUSED") "Продолжить" else "Пауза") {
                                        ctx.startService(Intent(ctx, RecordingService::class.java).setAction(if (state == "PAUSED") RecordingService.RESUME else RecordingService.PAUSE))
                                    }
                                    SmallButton("Завершить") { ctx.startService(Intent(ctx, RecordingService::class.java).setAction(RecordingService.STOP)) }
                                }
                            } else if (state == "PREPARING" || state == "SAVING") {
                                Text(if (state == "PREPARING") "ПОДГОТОВКА..." else "СОХРАНЕНИЕ...", Modifier.padding(vertical = 16.dp), color = TextMuted, fontSize = 12.sp)
                            } else {
                                SmallButton("НАЧАТЬ ЗАПИСЬ", Modifier.fillMaxWidth().height(52.dp), onStart)
                            }
                            if (error != null) {
                                Spacer(Modifier.height(18.dp))
                                Text(error!!, color = Color(0xFFFF8585), fontSize = 12.sp)
                            }
                            Spacer(Modifier.height(40.dp))
                            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(SurfaceGray).padding(16.dp)) {
                                InfoRow("Качество", "$res · ${if (fps == 0) "Авто" else "$fps FPS"}")
                                DividerLine()
                                InfoRow("Битрейт", "$bitrate Мбит/с")
                                DividerLine()
                                InfoRow("Звук", when (audio) { "MIC" -> "Микрофон"; "INTERNAL" -> "Звук телефона"; else -> "Без звука" })
                                Spacer(Modifier.height(14.dp))
                                Text("ИСТОЧНИК ЗВУКА", fontSize = 11.sp, color = TextMuted, letterSpacing = 1.2.sp)
                                Spacer(Modifier.height(9.dp))
                                ChoiceGroup("", audio, listOf("Без звука" to "NONE", "Микрофон" to "MIC", "Звук телефона" to "INTERNAL")) {
                                    audio = it
                                    prefs.edit().putString("audio", audio).apply()
                                }
                            }
                        }
                    }
                    1 -> {
                        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp)) {
                            Text("ФАЙЛЫ", fontSize = 12.sp, color = TextMuted, letterSpacing = 1.5.sp)
                            Spacer(Modifier.height(20.dp))
                            if (videos.isEmpty()) Text("Записей пока нет", color = TextMuted, fontSize = 14.sp)
                            videos.forEach { uri ->
                                Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text(uri.lastPathSegment ?: "Видео", fontSize = 14.sp)
                                        Text("MP4", color = TextMuted, fontSize = 11.sp)
                                    }
                                    Text("ОТКРЫТЬ", Modifier.clickable {
                                        ctx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/mp4").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                                    }.padding(8.dp), color = TextMuted, fontSize = 11.sp)
                                    Text("УДАЛИТЬ", Modifier.clickable {
                                        ctx.contentResolver.delete(uri, null, null); videos = videos - uri
                                    }.padding(8.dp), color = TextMuted, fontSize = 11.sp)
                                }
                                DividerLine()
                            }
                        }
                    }
                    else -> {
                        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
                            Text("НАСТРОЙКИ", Modifier.padding(top = 30.dp, bottom = 22.dp), fontSize = 12.sp, color = TextMuted, letterSpacing = 1.5.sp)
                            ChoiceGroup("Разрешение", res, listOf("480p", "720p", "1080p", "1440p").map { it to it }) {
                                res = it
                                prefs.edit().putString("resolution", res).apply()
                            }
                            Spacer(Modifier.height(22.dp))
                            ChoiceGroup("Частота кадров", fps.toString(), listOf("Авто" to "0", "24" to "24", "30" to "30", "60" to "60")) {
                                fps = it.toInt()
                                prefs.edit().putInt("fps", fps).apply()
                            }
                            Spacer(Modifier.height(22.dp))
                            ChoiceGroup("Битрейт", bitrate.toString(), listOf("4" to "4", "8" to "8", "12" to "12", "16" to "16", "24" to "24").map { (label, value) -> "$label Мбит" to value }) {
                                bitrate = it.toInt()
                                prefs.edit().putInt("bitrate", bitrate * 1000000).apply()
                            }
                            Spacer(Modifier.height(26.dp))
                            Text("ИСТОЧНИК ЗВУКА", fontSize = 11.sp, color = TextMuted, letterSpacing = 1.2.sp)
                            Spacer(Modifier.height(10.dp))
                            ChoiceGroup("", audio, listOf("Без звука" to "NONE", "Микрофон" to "MIC", "Звук телефона" to "INTERNAL")) {
                                audio = it
                                prefs.edit().putString("audio", audio).apply()
                            }
                            if (audio == "INTERNAL" && Build.VERSION.SDK_INT < 29) {
                                Text("Захват звука телефона доступен с Android 10.", color = TextMuted, fontSize = 11.sp, modifier = Modifier.padding(top = 8.dp))
                            }
                            Spacer(Modifier.height(28.dp))
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().background(SurfaceGray).padding(vertical = 14.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                    NavLabel("ЗАПИСЬ", tab == 0) { tab = 0 }
                    NavLabel("ФАЙЛЫ", tab == 1) { tab = 1 }
                    NavLabel("НАСТРОЙКИ", tab == 2) { tab = 2 }
                }
            }
        }
    }
}

private fun cycle(current: String, values: List<String>): String {
    val i = values.indexOf(current)
    return values[(i + 1).mod(values.size)]
}
private fun cycleInt(current: Int, values: List<Int>): Int {
    val i = values.indexOf(current)
    return values[(i + 1).mod(values.size)]
}

@Composable
private fun SmallButton(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(modifier.heightIn(min = 46.dp).clip(RoundedCornerShape(8.dp)).background(Raised).clickable { onClick() }.padding(horizontal = 20.dp, vertical = 14.dp), contentAlignment = Alignment.Center) {
        Text(label, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = TextMain)
    }
}
@Composable
private fun InfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), color = TextMuted, fontSize = 13.sp)
        Text(value, fontSize = 13.sp)
    }
}
@Composable
private fun ChoiceGroup(
    title: String,
    selected: String,
    options: List<Pair<String, String>>,
    onSelect: (String) -> Unit
) {
    Column(Modifier.fillMaxWidth()) {
        if (title.isNotEmpty()) {
            Text(title, fontSize = 13.sp, color = TextMuted)
            Spacer(Modifier.height(9.dp))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            options.forEach { (label, value) ->
                val active = selected == value
                Box(
                    Modifier.weight(1f).heightIn(min = 44.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (active) Color(0xFF555555) else SurfaceGray)
                        .clickable { onSelect(value) }
                        .padding(horizontal = 5.dp, vertical = 11.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(label, color = if (active) Color.White else TextMuted, fontSize = 11.sp, fontWeight = if (active) FontWeight.Bold else FontWeight.Normal)
                }
            }
        }
    }
}

@Composable
private fun NavLabel(label: String, selected: Boolean, onClick: () -> Unit) {
    Text(label, Modifier.clickable { onClick() }.padding(horizontal = 8.dp, vertical = 4.dp), color = if (selected) TextMain else TextMuted, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp)
}
@Composable
private fun DividerLine() { Spacer(Modifier.fillMaxWidth().height(1.dp).background(Line)) }
