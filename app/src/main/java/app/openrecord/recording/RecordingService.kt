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
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.core.app.NotificationCompat
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Owns one recording session. Android lifecycle callbacks stay on the service thread;
 * codec preparation and finalization run on a dedicated serialized worker.
 */
class RecordingService : Service() {
    companion object {
        private const val TAG = "OpenRecord"
        private const val NOTIFICATION_ID = 42
        private const val CHANNEL_ID = "openrecord_recording"
        const val START = "openrecord.START"
        const val PAUSE = "openrecord.PAUSE"
        const val RESUME = "openrecord.RESUME"
        const val STOP = "openrecord.STOP"
        const val STATUS = "openrecord.STATUS"
    }

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val stopQueued = AtomicBoolean(false)
    private val startQueued = AtomicBoolean(false)

    @Volatile private var engine: Engine? = null
    @Volatile private var output: Output? = null
    @Volatile private var projection: MediaProjection? = null

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            main.post {
                if (!stopQueued.get()) stopRecording(delete = false)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            START -> startCapture(intent)
            PAUSE -> worker.execute {
                engine?.pause()
                main.post { if (!stopQueued.get()) sendState("PAUSED") }
            }
            RESUME -> worker.execute {
                engine?.resume()
                main.post { if (!stopQueued.get()) sendState("RECORDING") }
            }
            STOP -> stopRecording(delete = false)
            else -> if (engine == null && !startQueued.get()) stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun startCapture(intent: Intent) {
        if (engine != null || !startQueued.compareAndSet(false, true)) return
        stopQueued.set(false)

        try {
            val resultCode = intent.getIntExtra("result", Activity.RESULT_CANCELED)
            val data = if (Build.VERSION.SDK_INT >= 33) {
                intent.getParcelableExtra("data", Intent::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra("data")
            }
            check(resultCode == Activity.RESULT_OK && data != null) {
                "Системное разрешение на запись экрана не получено"
            }

            val mode = intent.getStringExtra("audioMode") ?: "MIC"
            val useMic = mode == "MIC"
            val useSystemAudio = mode == "INTERNAL"
            check(mode == "NONE" || useMic || useSystemAudio) { "Неизвестный источник звука: $mode" }
            if (useSystemAudio && Build.VERSION.SDK_INT < 29) {
                error("Звук телефона поддерживается начиная с Android 10")
            }

            var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            if (useMic && Build.VERSION.SDK_INT >= 30) {
                types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            }
            startForeground(NOTIFICATION_ID, notification(), types)

            val p = getSystemService(MediaProjectionManager::class.java)
                .getMediaProjection(resultCode, data!!)
            p.registerCallback(projectionCallback, main)
            projection = p
            sendState("PREPARING")

            worker.execute {
                var createdOutput: Output? = null
                try {
                    val prefs = Prefs(this)
                    prefs.resolution = when (intent.getStringExtra("resolution") ?: "1080p") {
                        "480p" -> 480
                        "720p" -> 720
                        "1080p" -> 1080
                        "1440p" -> 1440
                        else -> 0
                    }
                    prefs.fps = intent.getIntExtra("fps", 30).let { if (it <= 0) 30 else it }
                    prefs.bitrateMbps = (intent.getIntExtra("bitrate", 8_000_000) / 1_000_000).coerceAtLeast(1)
                    prefs.hevc = false
                    prefs.orientation = 0

                    check(!stopQueued.get()) { "Запись отменена" }
                    val candidates = Caps.candidates(this, prefs)
                    check(candidates.isNotEmpty()) { "На устройстве не найден совместимый видеокодировщик" }
                    Log.i(TAG, "Encoder candidates: " + candidates.joinToString { it.label })

                    val recordingOutput = Outputs.create(this, prefs, video = true)
                    createdOutput = recordingOutput
                    output = recordingOutput
                    val config = Engine.Cfg(
                        true,
                        useSystemAudio,
                        useMic,
                        candidates,
                        { candidate -> Caps.bitrate(prefs, candidate) },
                        resources.displayMetrics.densityDpi,
                        prefs.sampleRate,
                        prefs.audioKbps * 1000,
                        prefs.sysGain,
                        prefs.micGain
                    )
                    val newEngine = Engine(config, p, recordingOutput) { message ->
                        main.post { stopRecording(delete = true, failure = message) }
                    }
                    engine = newEngine
                    check(!stopQueued.get()) { "Запись отменена" }
                    newEngine.start()

                    main.post {
                        startQueued.set(false)
                        if (!stopQueued.get()) {
                            Log.i(TAG, "Recording started: " + (newEngine.chosen?.label ?: "audio"))
                            sendState("RECORDING")
                        }
                    }
                } catch (failure: Throwable) {
                    Log.e(TAG, "Recording startup failed", failure)
                    try { createdOutput?.finish(false) } catch (closeError: Throwable) {
                        Log.e(TAG, "Output cleanup failed", closeError)
                    }
                    engine = null
                    output = null
                    try { p.unregisterCallback(projectionCallback) } catch (_: Throwable) { }
                    try { p.stop() } catch (_: Throwable) { }
                    if (projection === p) projection = null
                    main.post {
                        startQueued.set(false)
                        sendState("ERROR", failure.message ?: failure.javaClass.simpleName)
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    }
                }
            }
        } catch (failure: Throwable) {
            Log.e(TAG, "Could not create recording session", failure)
            startQueued.set(false)
            sendState("ERROR", failure.message ?: failure.javaClass.simpleName)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun stopRecording(delete: Boolean, failure: String? = null) {
        if (!stopQueued.compareAndSet(false, true)) return
        sendState(if (failure == null) "SAVING" else "ERROR", failure)

        worker.execute {
            val activeEngine = engine
            val activeOutput = output
            val ok = try {
                activeEngine?.stop() ?: false
            } catch (stopError: Throwable) {
                Log.e(TAG, "Engine stop failed", stopError)
                false
            }
            try {
                activeOutput?.finish(ok && !delete)
            } catch (outputError: Throwable) {
                Log.e(TAG, "Output finalization failed", outputError)
            }
            try { projection?.unregisterCallback(projectionCallback) } catch (_: Throwable) { }
            try { projection?.stop() } catch (_: Throwable) { }

            main.post {
                engine = null
                output = null
                projection = null
                startQueued.set(false)
                if (failure != null) sendState("ERROR", failure) else sendState("IDLE")
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    private fun sendState(state: String, message: String? = null) {
        val event = Intent(STATUS).setPackage(packageName).putExtra("state", state)
        if (message != null) event.putExtra("message", message)
        sendBroadcast(event)
    }

    private fun notification(): Notification {
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Запись экрана", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val stop = PendingIntent.getService(
            this, 9, Intent(this, RecordingService::class.java).setAction(STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setContentTitle("OpenRecord")
            .setContentText("Идёт запись экрана")
            .setOngoing(true)
            .addAction(android.R.drawable.ic_media_pause, "Остановить", stop)
            .build()
    }

    override fun onDestroy() {
        if (engine != null || output != null) stopRecording(delete = true)
        worker.shutdown()
        super.onDestroy()
    }
}
