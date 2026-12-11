package com.alert360.app.alert

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import com.alert360.core.alert.AlertEvent
import com.alert360.core.alert.Json
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * One folder per monitoring session under
 * `Android/data/com.alert360.app/files/sessions/<yyyyMMdd-HHmmss>/`:
 *
 *  - `session.json`   source, settings, device, start time
 *  - `alerts.jsonl`   one AlertEvent per line (schema alert360.alert/1)
 *  - `snapshots/`     JPEG of the view at alert time, box drawn
 *  - `clips/`         MP4 around each alert (pre-roll + post-roll)
 *
 * Copy the folder next to the drive's footage for BetterDashcams import.
 */
class SessionLog(context: Context, sessionInfo: Map<String, Any?>) {
    val startedAtMs = System.currentTimeMillis()
    val dir: File = File(context.getExternalFilesDir("sessions"), SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(startedAtMs))).apply { mkdirs() }
    private val alertsFile = File(dir, "alerts.jsonl")

    init {
        File(dir, "session.json").writeText(
            Json.value(
                linkedMapOf(
                    "schema" to "alert360.session/1",
                    "started_at" to java.time.Instant.ofEpochMilli(startedAtMs).toString(),
                    "device" to "${Build.MANUFACTURER} ${Build.MODEL}",
                    "android" to Build.VERSION.RELEASE,
                ) + sessionInfo,
            ),
        )
        File(dir, "snapshots").mkdirs()
        File(dir, "clips").mkdirs()
    }

    @Synchronized
    fun append(event: AlertEvent) {
        alertsFile.appendText(event.toJson() + "\n")
    }

    fun saveSnapshot(name: String, bmp: Bitmap): String {
        val f = File(dir, "snapshots/$name.jpg")
        FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.JPEG, 85, it) }
        return "snapshots/$name.jpg"
    }

    fun clipFile(name: String): File = File(dir, "clips/$name.mp4")

    companion object {
        fun sessionsRoot(context: Context): File? = context.getExternalFilesDir("sessions")
    }
}
