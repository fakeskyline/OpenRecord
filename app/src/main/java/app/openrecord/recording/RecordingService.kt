package app.openrecord.recording

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.app.NotificationCompat

class RecordingService : Service() {
    private var projection: MediaProjection? = null
    private var engine: ProjectionRecorder? = null
    private var stopping = false

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            if (!stopping) {
                Log.w(TAG, "Projection revoked by system")
                stopRecording(false)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            START -> startCapture(intent)
            PAUSE -> engine?.pause()
            RESUME -> engine?.resume()
            STOP -> stopRecording(false)
        }
        return START_NOT_STICKY
    }

    private fun startCapture(intent: Intent) {
        if (engine != null) return
        try {
            val resultCode = intent.getIntExtra("result", Activity.RESULT_CANCELED)
            val data = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra("data", Intent::class.java)
                else @Suppress("DEPRECATION") intent.getParcelableExtra("data")
            check(resultCode == Activity.RESULT_OK && data != null) { "Системное разрешение на запись экрана не получено" }

            val mode = intent.getStringExtra("audioMode") ?: "MIC"
            val mic = mode == "MIC"
            val internal = mode == "INTERNAL"
            if (internal && Build.VERSION.SDK_INT < 29) error("Звук телефона поддерживается начиная с Android 10")
            if (Build.VERSION.SDK_INT >= 29) {
                var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                if (mic) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                startForeground(NOTIFICATION_ID, notification(), type)
            } else startForeground(NOTIFICATION_ID, notification())

            projection = (getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager).getMediaProjection(resultCode, data!!)
            projection!!.registerCallback(projectionCallback, null)

            engine = ProjectionRecorder(
                this,
                projection!!,
                intent.getStringExtra("resolution") ?: "1080p",
                intent.getIntExtra("fps", 30),
                intent.getIntExtra("bitrate", 8000000),
                mode,
                intent.getIntExtra("channels", 1),
                ProjectionRecorder.FailureListener { failure ->
                    Handler(Looper.getMainLooper()).post {
                        Log.e(TAG, "Recording worker failed", failure)
                        stopRecording(true)
                        sendState("ERROR", "Ошибка кодировщика: ${failure.message ?: failure.javaClass.simpleName}")
                    }
                }
            )
            engine!!.start()
            sendState("RECORDING")
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to start capture", t)
            stopRecording(true)
            sendState("ERROR", "Не удалось начать запись: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    private fun stopRecording(delete: Boolean) {
        if (stopping) return
        stopping = true
        try { engine?.stop(delete) } catch (t: Throwable) { Log.e(TAG, "Stop failed", t) }
        engine = null
        try { projection?.unregisterCallback(projectionCallback) } catch (_: Throwable) {}
        try { projection?.stop() } catch (_: Throwable) {}
        projection = null
        stopping = false
        sendState("IDLE")
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun sendState(state: String, message: String? = null) {
        val event = Intent(STATUS).setPackage(packageName).putExtra("state", state)
        if (message != null) event.putExtra("message", message)
        sendBroadcast(event)
    }

    private fun notification(): Notification {
        val channel = "openrecord_capture"
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(channel, "Запись экрана", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val stop = PendingIntent.getService(this, 9, Intent(this, RecordingService::class.java).setAction(STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, channel)
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setContentTitle("Запись экрана")
            .setContentText("Идёт захват экрана")
            .setOngoing(true)
            .addAction(android.R.drawable.ic_media_pause, "Остановить", stop)
            .build()
    }

    override fun onDestroy() {
        if (engine != null) stopRecording(false)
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
