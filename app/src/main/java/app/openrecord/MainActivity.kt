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
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import app.openrecord.recording.RecordingService

private val GoogleSans = FontFamily(Font(R.font.google_sans_flex))
private val Ink = Color(0xFF101114)
private val Panel = Color(0xFF1B1D22)
private val Accent = Color(0xFFFF5B64)
private val Muted = Color(0xFF9A9DA7)

class MainActivity : ComponentActivity() {
    private val projectionLauncher by lazy {
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK && result.data != null) {
                val prefs = getSharedPreferences("openrecord", MODE_PRIVATE)
                val service = Intent(this, RecordingService::class.java).apply {
                    action = RecordingService.START
                    putExtra("result", result.resultCode)
                    putExtra("data", result.data)
                    putExtra("resolution", prefs.getString("resolution", "1080p"))
                    putExtra("fps", prefs.getInt("fps", 30))
                    putExtra("bitrate", prefs.getInt("bitrate", 8000000))
                    putExtra("audio", prefs.getString("audio", "MIC") == "MIC")
                    putExtra("channels", prefs.getInt("channels", 1))
                }
                try {
                    ContextCompat.startForegroundService(this, service)
                } catch (e: Exception) {
                    android.widget.Toast.makeText(this, "Не удалось запустить запись: ${e.message}", android.widget.Toast.LENGTH_LONG).show()
                }
            }
        }
    }
    private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) openProjection() else android.widget.Toast.makeText(this, "Разреши доступ к микрофону или отключи звук в настройках.", android.widget.Toast.LENGTH_LONG).show()
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { OpenRecordUi { startCapture() } }
    }
    private fun startCapture() {
        if (getSharedPreferences("openrecord", 0).getString("audio", "MIC") == "MIC" &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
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
    var res by remember { mutableStateOf(prefs.getString("resolution", "1080p")!!) }
    var fps by remember { mutableIntStateOf(prefs.getInt("fps", 30)) }
    var bitrate by remember { mutableFloatStateOf(prefs.getInt("bitrate", 8000000) / 1000000f) }
    var audio by remember { mutableStateOf(prefs.getString("audio", "MIC")!!) }
    var channels by remember { mutableIntStateOf(prefs.getInt("channels", 1)) }
    var theme by remember { mutableStateOf(prefs.getString("theme", "DARK")!!) }
    var videos by remember { mutableStateOf(emptyList<Uri>()) }

    DisposableEffect(Unit) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                val newState = intent?.getStringExtra("state") ?: "IDLE"
                state = newState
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

    val dark = theme == "DARK" || (theme == "SYSTEM" && isSystemInDarkTheme())
    val scheme = if (dark) darkColorScheme(
        primary = Accent, onPrimary = Color.White, background = Ink, surface = Panel,
        onBackground = Color(0xFFF3F3F5), onSurface = Color(0xFFF3F3F5),
        secondary = Color(0xFFB7C7FF), surfaceVariant = Color(0xFF292C33)
    ) else lightColorScheme(primary = Color(0xFFC62838), background = Color(0xFFF6F5F4), surface = Color.White)
    MaterialTheme(colorScheme = scheme, typography = Typography(
        headlineLarge = MaterialTheme.typography.headlineLarge.copy(fontFamily = GoogleSans, fontWeight = FontWeight.Bold),
        headlineMedium = MaterialTheme.typography.headlineMedium.copy(fontFamily = GoogleSans, fontWeight = FontWeight.Bold),
        titleLarge = MaterialTheme.typography.titleLarge.copy(fontFamily = GoogleSans, fontWeight = FontWeight.SemiBold),
        titleMedium = MaterialTheme.typography.titleMedium.copy(fontFamily = GoogleSans, fontWeight = FontWeight.Medium),
        bodyLarge = MaterialTheme.typography.bodyLarge.copy(fontFamily = GoogleSans),
        bodyMedium = MaterialTheme.typography.bodyMedium.copy(fontFamily = GoogleSans),
        labelLarge = MaterialTheme.typography.labelLarge.copy(fontFamily = GoogleSans, fontWeight = FontWeight.SemiBold)
    )) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            bottomBar = {
                NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                    NavigationBarItem(selected = tab == 0, onClick = { tab = 0 }, icon = { Icon(Icons.Default.FiberManualRecord, null) }, label = { Text("Запись") })
                    NavigationBarItem(selected = tab == 1, onClick = { tab = 1 }, icon = { Icon(Icons.Default.VideoLibrary, null) }, label = { Text("Медиатека") })
                    NavigationBarItem(selected = tab == 2, onClick = { tab = 2 }, icon = { Icon(Icons.Default.Tune, null) }, label = { Text("Настройки") })
                }
            }
        ) { padding ->
            Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = 22.dp).verticalScroll(rememberScrollState())) {
                Spacer(Modifier.height(24.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("OPENRECORD", color = Muted, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
                        Text(when (tab) { 0 -> "Запись экрана"; 1 -> "Медиатека"; else -> "Настройки" }, style = MaterialTheme.typography.headlineMedium)
                    }
                    Surface(shape = CircleShape, color = if (state == "RECORDING") Accent.copy(alpha = .16f) else MaterialTheme.colorScheme.surfaceVariant) {
                        Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(7.dp).background(if (state == "RECORDING") Accent else Muted, CircleShape))
                            Spacer(Modifier.width(7.dp))
                            Text(if (state == "RECORDING") "REC" else if (state == "PAUSED") "ПАУЗА" else "ГОТОВО", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
                Spacer(Modifier.height(26.dp))
                when (tab) {
                    0 -> {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(30.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                        ) {
                            Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(if (state == "RECORDING") "Запись идёт" else if (state == "PAUSED") "Запись на паузе" else "Готов к захвату", style = MaterialTheme.typography.titleLarge)
                                Spacer(Modifier.height(8.dp))
                                Text(if (state == "RECORDING") "Экран записывается прямо сейчас" else "Всё необходимое — в одном касании", color = Muted, style = MaterialTheme.typography.bodyMedium)
                                Spacer(Modifier.height(30.dp))
                                if (state == "RECORDING" || state == "PAUSED") {
                                    Surface(shape = CircleShape, color = Accent.copy(alpha = .13f), modifier = Modifier.size(116.dp)) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(if (state == "PAUSED") Icons.Default.Pause else Icons.Default.FiberManualRecord, null, tint = Accent, modifier = Modifier.size(48.dp))
                                        }
                                    }
                                    Spacer(Modifier.height(24.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Button(onClick = {
                                            ctx.startService(Intent(ctx, RecordingService::class.java).setAction(if (state == "PAUSED") RecordingService.RESUME else RecordingService.PAUSE))
                                        }, shape = RoundedCornerShape(16.dp)) {
                                            Icon(if (state == "PAUSED") Icons.Default.PlayArrow else Icons.Default.Pause, null)
                                            Text(if (state == "PAUSED") " Продолжить" else " Пауза")
                                        }
                                        OutlinedButton(onClick = { ctx.startService(Intent(ctx, RecordingService::class.java).setAction(RecordingService.STOP)) }, shape = RoundedCornerShape(16.dp)) {
                                            Icon(Icons.Default.Stop, null); Text(" Стоп")
                                        }
                                    }
                                } else {
                                    Surface(shape = CircleShape, color = Accent.copy(alpha = .13f), modifier = Modifier.size(116.dp)) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(Icons.Default.FiberManualRecord, null, tint = Accent, modifier = Modifier.size(54.dp))
                                        }
                                    }
                                    Spacer(Modifier.height(24.dp))
                                    Button(onClick = onStart, modifier = Modifier.fillMaxWidth().height(54.dp), shape = RoundedCornerShape(18.dp), colors = ButtonDefaults.buttonColors(containerColor = Accent)) {
                                        Icon(Icons.Default.FiberManualRecord, null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(10.dp))
                                        Text("Начать запись", fontSize = 16.sp)
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(18.dp))
                        Text("ТЕКУЩИЙ ПРОФИЛЬ", color = Muted, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp)
                        Spacer(Modifier.height(10.dp))
                        Card(shape = RoundedCornerShape(22.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                            Column {
                                ProfileRow(Icons.Default.HighQuality, "Качество", "$res · $fps FPS")
                                HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
                                ProfileRow(Icons.Default.Speed, "Битрейт", "${bitrate.toInt()} Мбит/с")
                                HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
                                ProfileRow(Icons.Default.Mic, "Звук", if (audio == "MIC") "Микрофон · ${if (channels == 1) "Моно" else "Стерео"}" else "Выключен")
                            }
                        }
                        if (error != null) {
                            Spacer(Modifier.height(12.dp))
                            Text(error!!, color = Accent, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    1 -> {
                        if (videos.isEmpty()) {
                            Card(shape = RoundedCornerShape(24.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                                Column(Modifier.fillMaxWidth().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                    Icon(Icons.Default.VideoLibrary, null, tint = Muted, modifier = Modifier.size(42.dp))
                                    Spacer(Modifier.height(12.dp))
                                    Text("Пока нет записей", style = MaterialTheme.typography.titleMedium)
                                    Text("Готовые видео появятся здесь", color = Muted)
                                }
                            }
                        } else {
                            videos.forEach { uri ->
                                Card(Modifier.fillMaxWidth().padding(bottom = 10.dp), shape = RoundedCornerShape(18.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Default.Movie, null, tint = Accent, modifier = Modifier.size(30.dp))
                                        Spacer(Modifier.width(12.dp))
                                        Text(uri.lastPathSegment ?: "Видео", Modifier.weight(1f), maxLines = 1)
                                        IconButton(onClick = { ctx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/mp4").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }) { Icon(Icons.Default.PlayArrow, "Открыть") }
                                        IconButton(onClick = { ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("video/mp4").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Поделиться")) }) { Icon(Icons.Default.Share, "Поделиться") }
                                        IconButton(onClick = { ctx.contentResolver.delete(uri, null, null); videos = videos - uri }) { Icon(Icons.Default.Delete, "Удалить") }
                                    }
                                }
                            }
                        }
                    }
                    else -> {
                        Text("ВИДЕО", color = Muted, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp)
                        Spacer(Modifier.height(8.dp))
                        Card(shape = RoundedCornerShape(22.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                            Column(Modifier.padding(horizontal = 16.dp)) {
                                Pick("Разрешение", res, listOf("144p","240p","360p","480p","720p","1080p","1440p")) { res = it; prefs.edit().putString("resolution", it).apply() }
                                HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
                                Pick("Частота кадров", if (fps == 0) "Авто" else "$fps FPS", listOf("Авто","24 FPS","30 FPS","48 FPS","60 FPS","90 FPS","120 FPS")) { fps = if (it == "Авто") 0 else it.substringBefore(" ").toInt().coerceAtMost(60); prefs.edit().putInt("fps", fps).apply() }
                                Text("Битрейт · ${bitrate.toInt()} Мбит/с", modifier = Modifier.padding(top = 14.dp), style = MaterialTheme.typography.bodyMedium)
                                Slider(bitrate, { bitrate = it; prefs.edit().putInt("bitrate", (it * 1000000).toInt()).apply() }, valueRange = 1f..40f)
                            }
                        }
                        Spacer(Modifier.height(20.dp))
                        Text("ЗВУК", color = Muted, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp)
                        Spacer(Modifier.height(8.dp))
                        Card(shape = RoundedCornerShape(22.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                            Column(Modifier.padding(horizontal = 16.dp)) {
                                Pick("Источник", if (audio == "MIC") "Микрофон" else "Без звука", listOf("Микрофон","Без звука")) { audio = if (it == "Микрофон") "MIC" else "NONE"; prefs.edit().putString("audio", audio).apply() }
                                HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
                                Pick("Каналы", if (channels == 1) "Моно" else "Стерео", listOf("Моно","Стерео")) { channels = if (it == "Моно") 1 else 2; prefs.edit().putInt("channels", channels).apply() }
                            }
                        }
                        Spacer(Modifier.height(20.dp))
                        Text("ВНЕШНИЙ ВИД", color = Muted, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp)
                        Spacer(Modifier.height(8.dp))
                        Card(shape = RoundedCornerShape(22.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                            Column(Modifier.padding(horizontal = 16.dp)) {
                                Pick("Тема", theme, listOf("SYSTEM","DARK","LIGHT")) { theme = it; prefs.edit().putString("theme", it).apply() }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun ProfileRow(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 15.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = Muted)
        Spacer(Modifier.width(14.dp))
        Text(title, Modifier.weight(1f))
        Text(value, color = Muted, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun Pick(title: String, selected: String, items: List<String>, onPick: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(selected, color = Muted) },
        trailingContent = {
            Box {
                TextButton(onClick = { expanded = true }) { Text("Изменить"); Icon(Icons.Default.ArrowDropDown, null) }
                DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                    items.forEach { item -> DropdownMenuItem(text = { Text(item) }, onClick = { expanded = false; onPick(item) }) }
                }
            }
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent)
    )
}
