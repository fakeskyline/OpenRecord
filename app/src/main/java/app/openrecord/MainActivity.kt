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
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import app.openrecord.recording.RecordingService

class MainActivity : ComponentActivity() {
    private val projectionLauncher by lazy { registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK && r.data != null) {
            val p=getSharedPreferences("openrecord",MODE_PRIVATE)
            val service=Intent(this,RecordingService::class.java).apply {
                action=RecordingService.START; putExtra("result",r.resultCode); putExtra("data",r.data)
                putExtra("resolution",p.getString("resolution","1080p")); putExtra("fps",p.getInt("fps",30))
                putExtra("bitrate",p.getInt("bitrate",8000000)); putExtra("audio",p.getString("audio","MIC")=="MIC")
                putExtra("channels",p.getInt("channels",2))
            }
            ContextCompat.startForegroundService(this,service)
        }
    } }
    private val micPermission=registerForActivityResult(ActivityResultContracts.RequestPermission()) { if(it) openProjection() }
    override fun onCreate(savedInstanceState: Bundle?) { super.onCreate(savedInstanceState); setContent { OpenRecordUi { startCapture() } } }
    private fun startCapture() {
        if(getSharedPreferences("openrecord",0).getString("audio","MIC")=="MIC" &&
            ContextCompat.checkSelfPermission(this,Manifest.permission.RECORD_AUDIO)!=android.content.pm.PackageManager.PERMISSION_GRANTED)
            micPermission.launch(Manifest.permission.RECORD_AUDIO) else openProjection()
    }
    private fun openProjection() { projectionLauncher.launch((getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager).createScreenCaptureIntent()) }
}

@Composable private fun OpenRecordUi(onStart:()->Unit) {
    val ctx= LocalContext.current
    val prefs= remember { ctx.getSharedPreferences("openrecord",Context.MODE_PRIVATE) }
    var tab by remember { mutableIntStateOf(0) }; var state by remember { mutableStateOf("IDLE") }
    var res by remember { mutableStateOf(prefs.getString("resolution","1080p")!!) }
    var fps by remember { mutableIntStateOf(prefs.getInt("fps",30)) }
    var bitrate by remember { mutableFloatStateOf(prefs.getInt("bitrate",8000000)/1000000f) }
    var audio by remember { mutableStateOf(prefs.getString("audio","MIC")!!) }
    var channels by remember { mutableIntStateOf(prefs.getInt("channels",2)) }
    var theme by remember { mutableStateOf(prefs.getString("theme","SYSTEM")!!) }
    var videos by remember { mutableStateOf(emptyList<Uri>()) }
    DisposableEffect(Unit) {
        val receiver=object:BroadcastReceiver(){ override fun onReceive(c:Context?,i:Intent?){ state=i?.getStringExtra("state")?:"IDLE"; i?.getStringExtra("message")?.let { android.widget.Toast.makeText(ctx,it,android.widget.Toast.LENGTH_LONG).show() } } }
        val filter=IntentFilter(RecordingService.STATUS)
        if(Build.VERSION.SDK_INT>=33) ctx.registerReceiver(receiver,filter,Context.RECEIVER_NOT_EXPORTED) else @Suppress("DEPRECATION") ctx.registerReceiver(receiver,filter)
        onDispose { runCatching { ctx.unregisterReceiver(receiver) } }
    }
    LaunchedEffect(tab) { if(tab==1) {
        val list=mutableListOf<Uri>()
        ctx.contentResolver.query(MediaStore.Video.Media.EXTERNAL_CONTENT_URI,arrayOf(MediaStore.Video.Media._ID),
            if(Build.VERSION.SDK_INT>=29) "${MediaStore.Video.Media.RELATIVE_PATH}=?" else null,
            if(Build.VERSION.SDK_INT>=29) arrayOf("Movies/OpenRecord/") else null,"${MediaStore.Video.Media.DATE_ADDED} DESC")?.use { c ->
            while(c.moveToNext()) list.add(Uri.withAppendedPath(MediaStore.Video.Media.EXTERNAL_CONTENT_URI,c.getLong(0).toString()))
        }; videos=list
    } }
    val dark=when(theme){"DARK"->true;"LIGHT"->false;else->isSystemInDarkTheme()}
    MaterialTheme(colorScheme=if(dark) darkColorScheme() else lightColorScheme()) {
        Scaffold(bottomBar={ NavigationBar {
            NavigationBarItem(tab==0,{tab=0},icon={Icon(Icons.Default.FiberManualRecord,null)},label={Text("Запись")})
            NavigationBarItem(tab==1,{tab=1},icon={Icon(Icons.Default.VideoLibrary,null)},label={Text("Записи")})
            NavigationBarItem(tab==2,{tab=2},icon={Icon(Icons.Default.Settings,null)},label={Text("Настройки")})
        } }) { pad ->
            Column(Modifier.fillMaxSize().padding(pad).padding(20.dp)) {
                Text("OpenRecord",style=MaterialTheme.typography.headlineMedium,fontWeight=FontWeight.SemiBold)
                when(tab) {
                    0 -> {
                        Text("Запись экрана",style=MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(28.dp))
                        Card(Modifier.fillMaxWidth()) { Column(Modifier.fillMaxWidth().padding(24.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                            Text(if(state=="RECORDING") "Идёт запись" else "Готово к записи",style=MaterialTheme.typography.titleLarge)
                            Spacer(Modifier.height(18.dp))
                            if(state=="RECORDING" || state=="PAUSED") {
                                if(state=="RECORDING") Button(onClick={ctx.startService(Intent(ctx,RecordingService::class.java).setAction(RecordingService.PAUSE))}) { Icon(Icons.Default.Pause,null); Text(" Пауза") }
                                else Button(onClick={ctx.startService(Intent(ctx,RecordingService::class.java).setAction(RecordingService.RESUME))}) { Icon(Icons.Default.PlayArrow,null); Text(" Продолжить") }
                                OutlinedButton(onClick={ctx.startService(Intent(ctx,RecordingService::class.java).setAction(RecordingService.STOP))}) { Text("Остановить") }
                            } else Button(onClick=onStart) { Icon(Icons.Default.FiberManualRecord,null); Text(" Начать запись") }
                        } }
                        Spacer(Modifier.height(16.dp))
                        ListItem(headlineContent={Text("$res · $fps FPS")},supportingContent={Text("Видео · ${bitrate.toInt()} Мбит/с")},leadingContent={Icon(Icons.Default.Tune,null)})
                        ListItem(headlineContent={Text(if(audio=="MIC") "Микрофон" else "Без звука")},supportingContent={Text(if(channels==1) "Моно" else "Стерео")},leadingContent={Icon(Icons.Default.Mic,null)})
                    }
                    1 -> {
                        Text("Сохранённые видео",style=MaterialTheme.typography.titleMedium)
                        if(videos.isEmpty()) Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){Text("Записей пока нет")}
                        else LazyColumn { items(videos) { u -> ListItem(headlineContent={Text(u.lastPathSegment?:"Видео")},leadingContent={Icon(Icons.Default.PlayCircle,null)},trailingContent={
                            Row {
                                IconButton(onClick={ctx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(u,"video/mp4").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))}){Icon(Icons.Default.PlayArrow,"Открыть")}
                                IconButton(onClick={ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("video/mp4").putExtra(Intent.EXTRA_STREAM,u).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),"Поделиться"))}){Icon(Icons.Default.Share,"Поделиться")}
                                IconButton(onClick={ctx.contentResolver.delete(u,null,null);videos=videos-u}){Icon(Icons.Default.Delete,"Удалить")}
                            }
                        }) } }
                    }
                    else -> {
                        Text("Видео",style=MaterialTheme.typography.titleMedium)
                        Pick("Разрешение",res,listOf("144p","240p","360p","480p","720p","1080p","1440p")){res=it;prefs.edit().putString("resolution",it).apply()}
                        Pick("FPS",if(fps==0)"Авто" else "$fps FPS",listOf("Авто","24 FPS","30 FPS","48 FPS","60 FPS","90 FPS","120 FPS")){fps=if(it=="Авто")0 else it.substringBefore(" ").toInt().coerceAtMost(60);prefs.edit().putInt("fps",fps).apply()}
                        Text("Битрейт: ${bitrate.toInt()} Мбит/с")
                        Slider(bitrate,{bitrate=it;prefs.edit().putInt("bitrate",(it*1000000).toInt()).apply()},valueRange=1f..40f)
                        HorizontalDivider()
                        Text("Аудио",style=MaterialTheme.typography.titleMedium)
                        Pick("Источник",if(audio=="MIC")"Микрофон" else "Без звука",listOf("Микрофон","Без звука")){audio=if(it=="Микрофон")"MIC" else "NONE";prefs.edit().putString("audio",audio).apply()}
                        Pick("Каналы",if(channels==1)"Моно" else "Стерео",listOf("Моно","Стерео")){channels=if(it=="Моно")1 else 2;prefs.edit().putInt("channels",channels).apply()}
                        HorizontalDivider()
                        Pick("Тема",theme,listOf("SYSTEM","LIGHT","DARK")){theme=it;prefs.edit().putString("theme",it).apply()}
                    }
                }
            }
        }
    }
}
@Composable private fun Pick(title:String,selected:String,items:List<String>,onPick:(String)->Unit) {
    var expanded by remember { mutableStateOf(false) }
    ListItem(headlineContent={Text(title)},supportingContent={Text(selected)},trailingContent={Box{
        TextButton(onClick={expanded=true}){Text("Изменить");Icon(Icons.Default.ArrowDropDown,null)}
        DropdownMenu(expanded,{expanded=false}){items.forEach{DropdownMenuItem(text={Text(it)},onClick={expanded=false;onPick(it)})}}
    }})
}