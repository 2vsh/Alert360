package com.alert360.app

import android.content.Context
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.alert360.app.source.FrameSink
import com.alert360.app.source.SourceInfo
import com.alert360.app.source.VideoFileSource
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Runs real footage-shaped video through the whole app pipeline on a device:
 * MediaCodec decode -> 360 remap -> EfficientDet vehicle detection -> ML Kit
 * OCR -> tracking/policy -> alert log + clip.
 *
 * The fixtures (tools/fixtures/) show a white pickup with "POLICE" on its side
 * sweeping from 60° to 110° on the car's right, and a plain pickup parked on
 * the left. Exactly one alert, on the right, is expected.
 */
@RunWith(AndroidJUnit4::class)
class EndToEndTest {
    private val ctx: Context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun asset(name: String): File {
        val f = File(ctx.cacheDir, name)
        InstrumentationRegistry.getInstrumentation().context.assets.open(name).use { i -> f.outputStream().use { i.copyTo(it) } }
        return f
    }

    private fun run(fixture: String, layout: LayoutType): List<JSONObject> {
        println("E2E pid=${android.os.Process.myPid()}")
        val settings = Settings(ctx).apply {
            source = SourceType.VIDEO_FILE
            this.layout = layout
            replayRealtime = false
            speak = false
            saveClips = true
            useGpu = false
            frontIsFirstLens = true
            mountYawDeg = 0f
            ocrBudget = 3
            // Emulator OCR takes ~3 s per crop (vs tens of ms on a Pixel).
            ocrTimeoutMs = 15_000
        }
        val file = asset(fixture)
        val pipeline = Pipeline(ctx, settings)
        val done = CountDownLatch(1)
        val sink = object : FrameSink by pipeline {
            override fun onSourceInfo(info: SourceInfo) { pipeline.onSourceInfo(info); infoHolder[0] = info }
            override fun onEnded() { pipeline.onEnded(); done.countDown() }
        }
        val source = VideoFileSource(ctx, Uri.fromFile(file), settings)
        source.start(sink)
        assertTrue("replay did not finish", done.await(300, TimeUnit.SECONDS))
        source.stop()
        val st = AppState.state.value
        println("E2E $fixture status=${st.status} source=${st.source} stats=${st.stats}")
        val dir = File(st.sessionDir ?: throw AssertionError("no session started; status=${st.status}"))
        pipeline.shutdown()
        println("E2E $fixture source=${infoHolder[0]?.description} stats=${AppState.state.value.stats}")
        val alerts = File(dir, "alerts.jsonl").takeIf { it.exists() }?.readLines()?.filter { it.isNotBlank() }?.map { JSONObject(it) } ?: emptyList()
        alerts.forEach { println("E2E alert: $it") }
        return alerts.also { lastDir = dir }
    }

    private val infoHolder = arrayOfNulls<SourceInfo>(1)
    private var lastDir: File? = null

    private fun checkSingleRightAlert(alerts: List<JSONObject>) {
        assertEquals("expected exactly one alert, got $alerts", 1, alerts.size)
        val a = alerts[0]
        assertEquals("marked", a.getString("kind"))
        val bearing = a.getDouble("bearing_deg")
        assertTrue("bearing $bearing should be on the right", bearing in 45.0..135.0)
        assertTrue(a.getString("spoken").startsWith("Marked police vehicle"))
        assertTrue(a.getJSONArray("reasons").toString().contains("POLICE"))
        // Snapshot saved; clip written by the time shutdown flushed.
        assertTrue(File(lastDir, a.getString("snapshot")).length() > 1000)
        val clip = File(lastDir, a.getString("clip"))
        val deadline = System.currentTimeMillis() + 30_000
        while (!(clip.exists() && clip.length() > 1000) && System.currentTimeMillis() < deadline) Thread.sleep(250)
        assertTrue("clip ${clip.path} missing", clip.length() > 1000)
    }

    @Test
    fun equirectReplayAlertsOnceOnTheRight() {
        checkSingleRightAlert(run("police_equirect.mp4", LayoutType.EQUIRECT))
    }

    @Test
    fun dualFisheyeReplayAlertsOnceOnTheRight() {
        Thread.sleep(1100) // new session folder name (second resolution)
        checkSingleRightAlert(run("police_dualfisheye.mp4", LayoutType.DUAL_FISHEYE))
    }
}
