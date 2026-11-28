package app.openrecord.recording

import android.app.*
import android.content.ContentValues
import android.content.Intent
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class RecordingService : Service() {
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var recorder: MediaRecorder? = null
    private var uri: android.net.Uri? = null
    private var descriptor: android.os.ParcelFileDescriptor? = null
    private var paused = false
    private val callback = object : MediaProjection.Callback() {
        override fun onStop() { runCatching { recorder?.stop() }; finish(false); stopSelf() }
    }
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            START -> startCapture(intent)
            PAUSE -> if (Build.VERSION.SDK_INT >= 24 && !paused) runCatching { recorder?.pause(); paused = true; sendBroadcast(Intent(STATUS).setPackage(packageName).putExtra("state", "PAUSED")) }
            RESUME -> if (Build.VERSION.SDK_INT >= 24 && paused) runCatching { recorder?.resume(); paused = false; sendBroadcast(Intent(STATUS).setPackage(packageName).putExtra("state", "RECORDING")) }
            STOP -> { runCatching { recorder?.stop() }; finish(false); stopSelf() }
        }
        return START_NOT_STICKY
    }
    private fun startCapture(i: Intent) {
        if (projection != null) return
        val code = i.getIntExtra("result", Activity.RESULT_CANCELED)
        val data: Intent? = if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra("data", Intent::class.java)
            else @Suppress("DEPRECATION") i.getParcelableExtra("data")
        if (code != Activity.RESULT_OK || data == null) { stopSelf(); return }
        val audio = i.getBooleanExtra("audio", true)
        val fgType = android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or
            if (audio) android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
        if (Build.VERSION.SDK_INT >= 29) startForeground(42, notification(), fgType) else startForeground(42, notification())
        try {
            projection = (getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager).getMediaProjection(code, data)
            projection!!.registerCallback(callback, null)
            val dm = resources.displayMetrics
            val longEdge = when (i.getStringExtra("resolution")) {
                "144p" -> 144; "240p" -> 240; "360p" -> 360; "480p" -> 480; "720p" -> 720; "1440p" -> 1440; else -> 1080
            }
            val ratio = dm.widthPixels.toFloat() / dm.heightPixels.coerceAtLeast(1)
            val h = minOf(longEdge, maxOf(dm.widthPixels, dm.heightPixels))
            val w = (h * ratio).toInt()
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, "OpenRecord_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".mp4")
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                if (Build.VERSION.SDK_INT >= 29) { put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/OpenRecord"); put(MediaStore.Video.Media.IS_PENDING, 1) }
            }
            uri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: error("Не удалось создать видео")
            descriptor = contentResolver.openFileDescriptor(uri!!, "w") ?: error("Не удалось открыть видео")
            recorder = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(this) else @Suppress("DEPRECATION") MediaRecorder()
            recorder!!.apply {
                if (audio) setAudioSource(MediaRecorder.AudioSource.MIC)
                setVideoSource(MediaRecorder.VideoSource.SURFACE)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                if (audio) { setAudioEncoder(MediaRecorder.AudioEncoder.AAC); setAudioChannels(i.getIntExtra("channels", 2).coerceIn(1,2)); setAudioEncodingBitRate(128000); setAudioSamplingRate(44100) }
                setVideoEncoder(MediaRecorder.VideoEncoder.H264)
                setVideoSize((w / 2 * 2).coerceAtLeast(2), (h / 2 * 2).coerceAtLeast(2))
                setVideoFrameRate((i.getIntExtra("fps", 30).takeIf { it > 0 } ?: 30).coerceIn(24,60))
                setVideoEncodingBitRate(i.getIntExtra("bitrate", 8000000).coerceIn(250000,40000000))
                setOutputFile(descriptor!!.fileDescriptor)
                prepare()
            }
            display = projection!!.createVirtualDisplay("OpenRecord", (w / 2 * 2).coerceAtLeast(2), (h / 2 * 2).coerceAtLeast(2), resources.displayMetrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, recorder!!.surface, null, null)
            recorder!!.start()
            sendBroadcast(Intent(STATUS).setPackage(packageName).putExtra("state", "RECORDING"))
        } catch (e: Exception) {
            sendBroadcast(Intent(STATUS).setPackage(packageName).putExtra("state", "ERROR").putExtra("message", e.message ?: "Ошибка записи"))
            finish(true); stopSelf()
        }
    }
    private fun finish(delete: Boolean) {
        runCatching { display?.release() }; display = null
        runCatching { recorder?.reset() }; runCatching { recorder?.release() }; recorder = null
        runCatching { projection?.unregisterCallback(callback) }; runCatching { projection?.stop() }; projection = null
        runCatching { descriptor?.close() }; descriptor = null
        uri?.let { u -> if (delete) runCatching { contentResolver.delete(u,null,null) } else if (Build.VERSION.SDK_INT >= 29)
            runCatching { contentResolver.update(u, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING,0) },null,null) } }
        uri = null
        sendBroadcast(Intent(STATUS).setPackage(packageName).putExtra("state","IDLE"))
    }
    private fun notification(): Notification {
        val id = "openrecord_recording"
        if (Build.VERSION.SDK_INT >= 26) getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(id,"Запись экрана",NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this,5,Intent(this,RecordingService::class.java).setAction(STOP),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this,id).setSmallIcon(android.R.drawable.presence_video_online).setContentTitle("OpenRecord")
            .setContentText("Идёт запись экрана").setOngoing(true).addAction(android.R.drawable.ic_media_pause,"Остановить",stop).build()
    }
    override fun onDestroy() { if (projection != null) finish(true); super.onDestroy() }
    companion object {
        const val START="openrecord.START"; const val PAUSE="openrecord.PAUSE"; const val RESUME="openrecord.RESUME"
        const val STOP="openrecord.STOP"; const val STATUS="openrecord.STATUS"
    }
}