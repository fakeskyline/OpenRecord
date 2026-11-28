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
import android.util.Log
import android.view.Display
import android.view.WindowManager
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
    private var finishing = false

    private val callback = object : MediaProjection.Callback() {
        override fun onStop() {
            if (finishing) return
            Log.i(TAG, "MediaProjection stopped by system")
            runCatching { recorder?.stop() }
            finishRecording(false)
            stopSelf()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            START -> startCapture(intent)
            PAUSE -> if (Build.VERSION.SDK_INT >= 24 && !paused) runCatching {
                recorder?.pause()
                paused = true
                sendState("PAUSED")
            }.onFailure { reportError(it) }
            RESUME -> if (Build.VERSION.SDK_INT >= 24 && paused) runCatching {
                recorder?.resume()
                paused = false
                sendState("RECORDING")
            }.onFailure { reportError(it) }
            STOP -> {
                runCatching { recorder?.stop() }
                finishRecording(false)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun startCapture(intent: Intent) {
        if (projection != null) return
        try {
            val resultCode = intent.getIntExtra("result", Activity.RESULT_CANCELED)
            val resultData: Intent? = if (Build.VERSION.SDK_INT >= 33) {
                intent.getParcelableExtra("data", Intent::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra("data")
            }
            check(resultCode == Activity.RESULT_OK && resultData != null) { "Разрешение на запись экрана не получено" }

            val withMic = intent.getBooleanExtra("audio", false)
            val type = if (Build.VERSION.SDK_INT >= 29) {
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or
                    if (withMic) android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
            } else 0
            if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIFICATION_ID, notification(), type)
            else startForeground(NOTIFICATION_ID, notification())

            projection = (getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager)
                .getMediaProjection(resultCode, resultData!!)
            projection!!.registerCallback(callback, null)

            val metrics = android.util.DisplayMetrics()
            @Suppress("DEPRECATION")
            (getSystemService(WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(metrics)
            val sourceWidth = metrics.widthPixels.coerceAtLeast(2)
            val sourceHeight = metrics.heightPixels.coerceAtLeast(2)
            val requestedLongEdge = when (intent.getStringExtra("resolution")) {
                "144p" -> 144; "240p" -> 240; "360p" -> 360; "480p" -> 480
                "720p" -> 720; "1440p" -> 1440; else -> 1080
            }
            val scale = minOf(1f, requestedLongEdge.toFloat() / maxOf(sourceWidth, sourceHeight))
            val outWidth = even(sourceWidth * scale)
            val outHeight = even(sourceHeight * scale)

            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, "OpenRecord_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".mp4")
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                if (Build.VERSION.SDK_INT >= 29) {
                    put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/OpenRecord")
                    put(MediaStore.Video.Media.IS_PENDING, 1)
                }
            }
            uri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: error("Не удалось создать файл в Movies/OpenRecord")
            descriptor = contentResolver.openFileDescriptor(uri!!, "w") ?: error("Не удалось открыть MP4 для записи")

            recorder = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(this) else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }
            recorder!!.apply {
                if (withMic) setAudioSource(MediaRecorder.AudioSource.MIC)
                setVideoSource(MediaRecorder.VideoSource.SURFACE)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                if (withMic) {
                    setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                    setAudioChannels(intent.getIntExtra("channels", 1).coerceIn(1, 2))
                    setAudioEncodingBitRate(96000)
                    setAudioSamplingRate(44100)
                }
                setVideoEncoder(MediaRecorder.VideoEncoder.H264)
                setVideoSize(outWidth, outHeight)
                val requestedFps = intent.getIntExtra("fps", 30).takeIf { it > 0 } ?: 30
                setVideoFrameRate(requestedFps.coerceIn(24, 60))
                setVideoEncodingBitRate(intent.getIntExtra("bitrate", 8000000).coerceIn(500000, 40000000))
                setOutputFile(descriptor!!.fileDescriptor)
                prepare()
            }

            display = projection!!.createVirtualDisplay(
                "OpenRecord",
                outWidth,
                outHeight,
                metrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                recorder!!.surface,
                null,
                null
            ) ?: error("Android не смог создать виртуальный экран")
            recorder!!.start()
            sendState("RECORDING")
            Log.i(TAG, "Recording started: ${outWidth}x${outHeight}")
        } catch (error: Throwable) {
            Log.e(TAG, "Unable to start recording", error)
            finishRecording(true)
            sendState("ERROR", friendlyError(error))
            stopSelf()
        }
    }

    private fun even(value: Float): Int = (value.toInt().coerceAtLeast(2) / 2) * 2

    private fun friendlyError(error: Throwable): String {
        val detail = error.message?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName
        return "Не удалось начать запись: $detail"
    }

    private fun reportError(error: Throwable) {
        Log.e(TAG, "Recording command failed", error)
        sendState("ERROR", friendlyError(error))
    }

    private fun sendState(state: String, message: String? = null) {
        val intent = Intent(STATUS).setPackage(packageName).putExtra("state", state)
        if (message != null) intent.putExtra("message", message)
        sendBroadcast(intent)
    }

    private fun finishRecording(delete: Boolean) {
        if (finishing) return
        finishing = true
        runCatching { display?.release() }
        display = null
        runCatching { recorder?.reset() }
        runCatching { recorder?.release() }
        recorder = null
        runCatching { projection?.unregisterCallback(callback) }
        runCatching { projection?.stop() }
        projection = null
        runCatching { descriptor?.close() }
        descriptor = null
        uri?.let { output ->
            if (delete) runCatching { contentResolver.delete(output, null, null) }
            else if (Build.VERSION.SDK_INT >= 29) runCatching {
                contentResolver.update(output, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
            }
        }
        uri = null
        paused = false
        finishing = false
        if (!delete) sendState("IDLE")
    }

    private fun notification(): Notification {
        val channelId = "openrecord_recording"
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(channelId, "Запись экрана", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val stopIntent = PendingIntent.getService(
            this, 5, Intent(this, RecordingService::class.java).setAction(STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, channelId)
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setContentTitle("OpenRecord")
            .setContentText("Идёт запись экрана")
            .setOngoing(true)
            .addAction(android.R.drawable.ic_media_pause, "Остановить", stopIntent)
            .build()
    }

    override fun onDestroy() {
        if (projection != null) {
            runCatching { recorder?.stop() }
            finishRecording(false)
        }
        super.onDestroy()
    }

    companion object {
        private const val TAG = "OpenRecord"
        private const val NOTIFICATION_ID = 42
        const val START = "openrecord.START"
        const val PAUSE = "openrecord.PAUSE"
        const val RESUME = "openrecord.RESUME"
        const val STOP = "openrecord.STOP"
        const val STATUS = "openrecord.STATUS"
    }
}
