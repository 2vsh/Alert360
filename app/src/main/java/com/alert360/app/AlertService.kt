package com.alert360.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.PowerManager
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import com.alert360.app.alert.Notifier
import com.alert360.app.source.FrameSource
import com.alert360.app.source.Insta360Support
import com.alert360.app.source.PhoneCameraSource
import com.alert360.app.source.UsbWebcamSource
import com.alert360.app.source.VideoFileSource

/**
 * Foreground service that owns the source and pipeline, so monitoring keeps
 * running with the screen off or another app (maps, music) in front. The
 * Insta360 SDK also drops the USB connection when its app is backgrounded
 * unless a foreground service holds it.
 */
class AlertService : LifecycleService() {
    private var source: FrameSource? = null
    private var pipeline: Pipeline? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_STOP -> { stopEverything(); stopSelf(); return START_NOT_STICKY }
        }
        if (source != null) return START_NOT_STICKY
        val settings = Settings(this)
        val notifier = Notifier(this)
        ServiceCompat.startForeground(this, Notifier.ID_SERVICE, notifier.serviceNotification(settings.source.label), foregroundTypes(settings.source))

        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "alert360:monitor").apply { acquire(6 * 60 * 60 * 1000L) }

        val p = Pipeline(this, settings).also { it.start() }
        pipeline = p
        val src: FrameSource = when (settings.source) {
            SourceType.INSTA360_USB -> Insta360Support.createSource(this, settings)
            SourceType.USB_WEBCAM -> UsbWebcamSource(this, settings)
            SourceType.PHONE_CAMERA -> PhoneCameraSource(this, this, settings)
            SourceType.VIDEO_FILE -> {
                val uri = settings.videoUri
                if (uri == null) {
                    AppState.status("Pick a video file first")
                    stopEverything(); stopSelf(); return START_NOT_STICKY
                }
                VideoFileSource(this, Uri.parse(uri), settings)
            }
        }
        source = src
        AppState.update { it.copy(running = true, status = "Starting ${settings.source.label}…", recentAlerts = emptyList(), stats = "") }
        src.start(p)
        return START_NOT_STICKY
    }

    private fun foregroundTypes(s: SourceType): Int {
        var t = when (s) {
            SourceType.PHONE_CAMERA, SourceType.USB_WEBCAM -> ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            else -> ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            t = t or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        }
        return t
    }

    private fun stopEverything() {
        runCatching { source?.stop() }
        source = null
        runCatching { pipeline?.shutdown() }
        pipeline = null
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        AppState.update { it.copy(running = false, status = "Stopped") }
    }

    override fun onDestroy() {
        stopEverything()
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "com.alert360.STOP"

        fun start(ctx: Context) = ContextCompat.startForegroundService(ctx, Intent(ctx, AlertService::class.java))
        fun stop(ctx: Context) = ctx.startService(Intent(ctx, AlertService::class.java).setAction(ACTION_STOP))
    }
}
