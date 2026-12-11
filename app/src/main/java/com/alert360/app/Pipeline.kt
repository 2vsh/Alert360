package com.alert360.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import android.util.Log
import com.alert360.app.alert.Announcer
import com.alert360.app.alert.ClipRecorder
import com.alert360.app.alert.LocationTracker
import com.alert360.app.alert.Notifier
import com.alert360.app.alert.SessionLog
import com.alert360.app.detect.PoliceModel
import com.alert360.app.detect.TextReader
import com.alert360.app.detect.VehicleDetector
import com.alert360.app.render.ViewRenderer
import com.alert360.app.source.FrameSink
import com.alert360.app.source.SourceInfo
import com.alert360.app.source.YuvPicture
import com.alert360.core.AlertEngine
import com.alert360.core.PendingAlert
import com.alert360.core.alert.AlertEvent
import com.alert360.core.detect.Box
import com.alert360.core.detect.KeywordMatcher
import com.alert360.core.detect.LightbarAnalyzer
import com.alert360.core.detect.Observation
import com.alert360.core.geometry.PerspectiveView
import com.alert360.core.geometry.Pinhole
import com.alert360.core.track.Track
import java.time.Instant
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Glue between a frame source and the core alert logic:
 *
 *   source pictures -> perspective views -> vehicle detector -> per-vehicle
 *   evidence (roof lights, OCR, optional police model) -> tracker/policy ->
 *   speech + notification + log + clip.
 *
 * Frames are dropped, never queued: if analysis is still busy when a new
 * picture arrives, that picture is skipped so alerts are never late because
 * of a backlog.
 */
class Pipeline(private val context: Context, private val settings: Settings) : FrameSink {
    private val analysis = Executors.newSingleThreadExecutor { r -> Thread(r, "analysis").apply { priority = Thread.MAX_PRIORITY } }
    private val busy = AtomicBoolean(false)
    private val readyLock = Object()

    private var renderer: ViewRenderer? = null
    private var views: List<PerspectiveView> = emptyList()
    private var planesPerFrame = 1
    private var sourceInfo: SourceInfo? = null

    // Two sets of view buffers: one being rendered into, one being analysed.
    private var renderBuf: Array<IntArray>? = null
    private var analysisBuf: Array<IntArray>? = null
    private var bitmaps: List<Bitmap> = emptyList()

    // Frame assembly for multi-plane sources.
    private var pendingPts = Long.MIN_VALUE
    private var pendingMask = 0
    private var pendingMediaMs: Long? = null

    private val detector by lazy { VehicleDetector(context, settings.useGpu, settings.detectorThreshold) }
    private val textReader by lazy { TextReader() }
    private val policeModel by lazy { PoliceModel.load(context, settings.useGpu) }
    private val matcher = KeywordMatcher()
    private val engine = AlertEngine()
    private val announcer = Announcer(context)
    private val notifier = Notifier(context)
    private val location = LocationTracker(context)
    private val clips = ClipRecorder()
    private var log: SessionLog? = null

    private val startElapsed = SystemClock.elapsedRealtime()
    private var processed = 0L
    private var dropped = 0L
    private var lastStatsMs = 0L
    private var lastPreviewMs = 0L
    private var stageMs = LongArray(4)

    fun start() {
        location.start()
    }

    fun sessionMs() = SystemClock.elapsedRealtime() - startElapsed

    // ---- FrameSink ---------------------------------------------------------

    override fun onSourceInfo(info: SourceInfo) {
        sourceInfo = info
        planesPerFrame = info.planesPerFrame
        val v = if (info.projection is Pinhole) {
            // A normal camera only sees ahead: one view matching its FOV, plus a zoomed centre.
            listOf(
                PerspectiveView("front", 0.0, -2.0, min(settings.phoneCameraHfovDeg.toDouble(), 90.0), 640, 640),
                PerspectiveView("front-zoom", 0.0, -2.0, 35.0, 640, 640),
            )
        } else {
            PerspectiveView.ring(4, 100.0, 640, -3.0) +
                // Distant cars ahead matter most (time to react): a 50° zoom view
                // doubles the detector's effective resolution there.
                PerspectiveView("front-zoom", 0.0, -2.0, 50.0, 640, 640)
        }
        AppState.status("Preparing ${v.size} views for ${info.description}…")
        // Load models now, not on the first vehicle.
        textReader.warmUp()
        val t0 = SystemClock.elapsedRealtime()
        val r = ViewRenderer(info.projection, v)
        synchronized(this) {
            views = v
            renderer = r
            renderBuf = r.newOutputs()
            analysisBuf = r.newOutputs()
            bitmaps = v.map { Bitmap.createBitmap(it.width, it.height, Bitmap.Config.ARGB_8888) }
            pendingMask = 0
        }
        if (log == null) {
            log = SessionLog(
                context,
                mapOf(
                    "source" to info.description, "source_file" to info.file,
                    "views" to v.map { "${it.name}@${it.yawDeg.toInt()}/${it.hfovDeg.toInt()}" },
                    "mount_yaw_deg" to settings.mountYawDeg, "front_is_first_lens" to settings.frontIsFirstLens,
                    "police_model" to policeModel.description, "detector_delegate" to detector.delegate,
                ),
            )
            AppState.update { it.copy(sessionDir = log!!.dir.absolutePath) }
        }
        AppState.update {
            it.copy(source = info.description, status = "Running (${SystemClock.elapsedRealtime() - t0} ms setup, detector ${detector.delegate}, police model: ${policeModel.description})")
        }
    }

    override fun onPicture(picture: YuvPicture, plane: Int, ptsUs: Long, mediaTimeMs: Long?) {
        val r: ViewRenderer
        val buf: Array<IntArray>
        synchronized(this) {
            r = renderer ?: return
            buf = renderBuf ?: return
        }
        val frameUs = 15_000L
        if (pendingMask != 0 && abs(ptsUs - pendingPts) > frameUs) {
            // A plane went missing; start over with this picture.
            pendingMask = 0
        }
        if (pendingMask == 0) {
            if (busy.get()) {
                dropped++
                return
            }
            pendingPts = ptsUs
            pendingMediaMs = mediaTimeMs
        }
        r.renderPlane(picture, plane, buf)
        pendingMask = pendingMask or (1 shl plane)
        if (pendingMask == (1 shl planesPerFrame) - 1) {
            pendingMask = 0
            submit(pendingMediaMs)
        }
    }

    private fun submit(mediaTimeMs: Long?) {
        if (!busy.compareAndSet(false, true)) {
            dropped++
            return
        }
        synchronized(this) {
            val t = renderBuf; renderBuf = analysisBuf; analysisBuf = t
        }
        val frameBuf = analysisBuf!!
        val sessionMs = sessionMs()
        analysis.execute {
            try {
                analyze(frameBuf, sessionMs, mediaTimeMs)
            } catch (e: Throwable) {
                Log.e(TAG, "analysis failed", e)
                AppState.status("Analysis error: ${e.message}")
            } finally {
                busy.set(false)
                synchronized(readyLock) { readyLock.notifyAll() }
            }
        }
    }

    override fun awaitReady() {
        synchronized(readyLock) {
            while (busy.get()) readyLock.wait(200)
        }
    }

    override fun onStatus(message: String) = AppState.status(message)

    override fun onError(message: String, error: Throwable?) {
        Log.e(TAG, message, error)
        AppState.status("⚠ $message")
        notifier.updateService(message)
    }

    override fun onEnded() {
        clips.flush()
        AppState.update { it.copy(status = it.status + " (source ended)") }
    }

    // ---- analysis ----------------------------------------------------------

    private data class Seen(val obs: Observation, val viewIndex: Int)

    private fun analyze(buf: Array<IntArray>, sessionMs: Long, mediaTimeMs: Long?) {
        val nowMs = mediaTimeMs ?: sessionMs
        val t0 = SystemClock.elapsedRealtime()
        for (i in views.indices) bitmaps[i].setPixels(buf[i], 0, views[i].width, 0, 0, views[i].width, views[i].height)

        // 1. Vehicles in every view.
        val seen = mutableListOf<Seen>()
        for ((vi, view) in views.withIndex()) {
            val boxes = detector.detect(bitmaps[vi])
            val policeBoxes = if (policeModel.hasDetector) policeModel.detectView(bitmaps[vi]) else emptyList()
            for (vb in boxes) {
                val b = vb.box
                val cx = b.centerX.toDouble(); val cy = b.centerY.toDouble()
                val elevation = view.elevationAt(cx, cy)
                // Our own roof/hood fills the bottom of every view on a roof mount.
                if (elevation < -35 || elevation > 20) continue
                if (b.width < 12 || b.height < 10) continue
                val obs = Observation(
                    timestampMs = nowMs,
                    viewName = view.name,
                    box = b,
                    label = vb.label,
                    detectorScore = vb.score,
                    bearingDeg = view.bearingAt(cx, cy),
                    elevationDeg = elevation,
                    angularWidthDeg = view.angularWidthDeg(b.left.toDouble(), b.right.toDouble()),
                    offCenter = abs(cx - view.width / 2.0) / (view.width / 2.0),
                    lights = LightbarAnalyzer.analyze(buf[vi], view.width, view.height, b),
                    classifier = policeBoxes.filter { iou(it.box, b) >= 0.3f }.maxByOrNull { it.evidence.marked + it.evidence.unmarked }?.evidence,
                )
                seen += Seen(obs, vi)
            }
        }
        val t1 = SystemClock.elapsedRealtime()

        // 2. Track.
        val touched = engine.associate(seen.map { it.obs }, nowMs)
        val viewOf = HashMap<String, Int>().apply { views.forEachIndexed { i, v -> put(v.name, i) } }

        // 3. Expensive evidence on a few tracks.
        for (track in engine.selectForAnalysis(touched, nowMs, settings.ocrBudget)) {
            val vi = viewOf[track.last.viewName] ?: continue
            val crop = crop(bitmaps[vi], track.last.box, minHeight = 200) ?: continue
            val ocrStart = SystemClock.elapsedRealtime()
            val text = textReader.read(crop, settings.ocrTimeoutMs)
            val hit = text?.let { matcher.match(it) }
            hit?.let { track.evidence.addText(it) }
            if (Log.isLoggable(TAG, Log.DEBUG) || BuildConfig.DEBUG) {
                Log.d(TAG, "OCR #${track.id} ${crop.width}x${crop.height} ${SystemClock.elapsedRealtime() - ocrStart} ms: " +
                    (text?.replace('\n', ' ') ?: "<none ${textReader.lastError ?: ""}>") + (hit?.let { " -> ${it.hits.map { h -> h.keyword }}" } ?: ""))
            }
            if (policeModel.hasClassifier) policeModel.classifyCrop(crop)?.let { track.evidence.addClassifier(it) }
            crop.recycle()
        }
        val t2 = SystemClock.elapsedRealtime()

        // 4. Decide and announce.
        val speed = location.speedMps()
        val alerts = engine.decide(touched, nowMs, speed)
        for (a in alerts) announce(a, sessionMs, mediaTimeMs, viewOf[a.track.last.viewName])

        // 5. Preview + clip buffer.
        val needMosaic = settings.saveClips || sessionMs - lastPreviewMs > 300
        if (needMosaic) {
            val mosaic = mosaic(engine.tracker.liveTracks, nowMs)
            if (settings.saveClips) clips.addFrame(sessionMs, mosaic)
            if (sessionMs - lastPreviewMs > 300) {
                lastPreviewMs = sessionMs
                AppState.update { it.copy(preview = mosaic) }
            }
        }
        val t3 = SystemClock.elapsedRealtime()

        processed++
        stageMs = longArrayOf(t1 - t0, t2 - t1, t3 - t2, t3 - t0)
        if (sessionMs - lastStatsMs > 1000) {
            lastStatsMs = sessionMs
            val fps = processed * 1000.0 / max(1L, sessionMs)
            AppState.update {
                it.copy(
                    stats = String.format(
                        Locale.US, "%.1f fps · dropped %d · detect %d ms · evidence %d ms · total %d ms · tracks %d · speed %s",
                        fps, dropped, stageMs[0], stageMs[1], stageMs[3], engine.tracker.liveTracks.size,
                        speed?.let { String.format(Locale.US, "%.0f mph", it * 2.237) } ?: "–",
                    ),
                )
            }
        }
    }

    private fun announce(a: PendingAlert, sessionMs: Long, mediaTimeMs: Long?, viewIndex: Int?) {
        val id = UUID.randomUUID().toString().substring(0, 8)
        if (settings.speak) announcer.say(a.spoken)
        notifier.alert(a.spoken, a.decision.reasons.joinToString("; "))
        val loc = location.last
        val lg = log
        var snapshot: String? = null
        if (lg != null && viewIndex != null) {
            val snap = bitmaps[viewIndex].copy(Bitmap.Config.ARGB_8888, true)
            drawBox(Canvas(snap), a.track.last.box, Color.RED, a.spoken)
            snapshot = runCatching { lg.saveSnapshot("alert-$id", snap) }.getOrNull()
            snap.recycle()
        }
        var clip: String? = null
        if (lg != null && settings.saveClips) {
            clip = "clips/alert-$id.mp4"
            clips.requestClip(sessionMs, lg.clipFile("alert-$id")) { ok -> if (!ok) Log.w(TAG, "clip $id failed") }
        }
        val event = AlertEvent(
            id = id,
            time = Instant.now(),
            sessionMs = sessionMs,
            mediaTimeMs = mediaTimeMs,
            kind = a.decision.kind,
            confidence = a.decision.confidence,
            bearingDeg = a.track.bearingDeg,
            direction = a.direction,
            motion = a.motion,
            spoken = a.spoken,
            reasons = a.decision.reasons,
            trackId = a.track.id,
            firstSeenSessionMs = a.track.firstSeenMs,
            latitude = loc?.latitude,
            longitude = loc?.longitude,
            speedMps = loc?.takeIf { it.hasSpeed() }?.speed?.toDouble(),
            headingDeg = loc?.takeIf { it.hasBearing() }?.bearing?.toDouble(),
            snapshot = snapshot,
            clip = clip,
            sourceFile = sourceInfo?.file,
            decisionLatencyMs = a.track.lastSeenMs - a.track.firstSeenMs,
        )
        lg?.append(event)
        val t = mediaTimeMs?.let { "@%d:%02d ".format(Locale.US, it / 60000, (it / 1000) % 60) } ?: ""
        AppState.addAlert("$t${a.spoken} (${a.decision.reasons.joinToString("; ")})")
        Log.i(TAG, "ALERT ${event.toJson()}")
    }

    /** Speaks a sample alert so the audio path can be checked in the car. */
    fun testAlert() = announcer.say("Marked police vehicle, right shoulder")

    private val boxPaint = Paint().apply { style = Paint.Style.STROKE; strokeWidth = 4f }
    private val textPaint = Paint().apply { color = Color.WHITE; textSize = 26f; isAntiAlias = true; setShadowLayer(3f, 0f, 0f, Color.BLACK) }

    private fun drawBox(c: Canvas, b: Box, color: Int, label: String?) {
        boxPaint.color = color
        c.drawRect(b.left, b.top, b.right, b.bottom, boxPaint)
        if (label != null) c.drawText(label, b.left, max(26f, b.top - 6), textPaint)
    }

    /** 2x2 (+ zoom) overview with tracked vehicles boxed; green = vehicle, yellow = some evidence, red = alerted. */
    private fun mosaic(tracks: List<Track>, nowMs: Long): Bitmap {
        val tile = 480
        val cols = 2
        val rows = (views.size + 1) / 2
        val out = Bitmap.createBitmap(tile * cols, tile * rows, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val p = Paint(Paint.FILTER_BITMAP_FLAG)
        for ((i, v) in views.withIndex()) {
            val dx = (i % cols) * tile; val dy = (i / cols) * tile
            c.drawBitmap(bitmaps[i], Rect(0, 0, v.width, v.height), RectF(dx.toFloat(), dy.toFloat(), (dx + tile).toFloat(), (dy + tile).toFloat()), p)
            val s = tile.toFloat() / v.width
            c.drawText(v.name, dx + 8f, dy + 30f, textPaint)
            for (t in tracks) {
                if (t.last.viewName != v.name || t.lastSeenMs != nowMs) continue
                val e = t.evidence
                val color = when {
                    t.alerted -> Color.RED
                    e.textFrames > 0 || e.emergencyLightScore() > 0.2 || e.markedScore > 0.5 -> Color.YELLOW
                    else -> Color.GREEN
                }
                val b = t.last.box
                drawBox(c, Box(dx + b.left * s, dy + b.top * s, dx + b.right * s, dy + b.bottom * s), color, "#${t.id} ${t.last.bearingDeg.toInt()}°")
            }
        }
        return out
    }

    private fun crop(src: Bitmap, b: Box, minHeight: Int): Bitmap? {
        val padX = b.width * 0.1f; val padY = b.height * 0.1f
        val l = max(0f, b.left - padX).toInt(); val t = max(0f, b.top - padY).toInt()
        val r = min(src.width.toFloat(), b.right + padX).toInt(); val bt = min(src.height.toFloat(), b.bottom + padY).toInt()
        if (r - l < 8 || bt - t < 8) return null
        // Always a new bitmap (createBitmap may return src itself), so callers can recycle it.
        val c = Bitmap.createBitmap(src, l, t, r - l, bt - t).let { if (it === src) src.copy(Bitmap.Config.ARGB_8888, false) else it }
        if (c.height >= minHeight) return c
        val scale = minHeight.toFloat() / c.height
        return Bitmap.createScaledBitmap(c, (c.width * scale).toInt(), minHeight, true).also { if (it !== c) c.recycle() }
    }

    private fun iou(a: Box, b: Box): Float {
        val iw = min(a.right, b.right) - max(a.left, b.left)
        val ih = min(a.bottom, b.bottom) - max(a.top, b.top)
        if (iw <= 0 || ih <= 0) return 0f
        val inter = iw * ih
        return inter / (a.width * a.height + b.width * b.height - inter)
    }

    fun shutdown() {
        location.stop()
        analysis.shutdown()
        runCatching { analysis.awaitTermination(2, java.util.concurrent.TimeUnit.SECONDS) }
        clips.shutdown()
        announcer.shutdown()
        runCatching { detector.close() }
        runCatching { textReader.close() }
        runCatching { policeModel.close() }
    }

    companion object { private const val TAG = "Pipeline" }
}
