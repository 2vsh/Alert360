package com.alert360.app

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit

enum class SourceType(val label: String) {
    INSTA360_USB("Insta360 over USB (SDK)"),
    USB_WEBCAM("USB webcam (UVC)"),
    PHONE_CAMERA("Phone back camera"),
    VIDEO_FILE("Replay a video file"),
}

/** How the source's pixels are laid out. AUTO picks from the source. */
enum class LayoutType(val label: String) {
    AUTO("Auto"),
    DUAL_FISHEYE("Dual fisheye, side by side"),
    TWO_TRACK_FISHEYE("Dual fisheye, one lens per track (X4/X5 .insv)"),
    EQUIRECT("Stitched 360 (equirectangular)"),
    PINHOLE("Normal camera"),
}

/** All user-tunable settings, persisted in SharedPreferences. */
class Settings(context: Context) {
    private val p: SharedPreferences = context.getSharedPreferences("alert360", Context.MODE_PRIVATE)

    var source: SourceType
        get() = runCatching { SourceType.valueOf(p.getString("source", null)!!) }.getOrDefault(SourceType.VIDEO_FILE)
        set(v) = p.edit { putString("source", v.name) }

    var layout: LayoutType
        get() = runCatching { LayoutType.valueOf(p.getString("layout", null)!!) }.getOrDefault(LayoutType.AUTO)
        set(v) = p.edit { putString("layout", v.name) }

    /** Last picked video, as a content:// URI string. */
    var videoUri: String?
        get() = p.getString("videoUri", null)
        set(v) = p.edit { putString("videoUri", v) }

    /**
     * Which fisheye faces the car's front. For side-by-side frames: true = left half.
     * For two-track files: true = Insta360 lens 0 (stream "00").
     */
    var frontIsFirstLens: Boolean
        get() = p.getBoolean("frontIsFirstLens", true)
        set(v) = p.edit { putBoolean("frontIsFirstLens", v) }

    /** Extra yaw correction for how the camera is mounted, degrees (+ = camera turned right). */
    var mountYawDeg: Float
        get() = p.getFloat("mountYaw", 0f)
        set(v) = p.edit { putFloat("mountYaw", v) }

    /** Fisheye field of view. X5/X4 lenses cover a bit over 190°; 200 is a good default. */
    var fisheyeFovDeg: Float
        get() = p.getFloat("fisheyeFov", 200f)
        set(v) = p.edit { putFloat("fisheyeFov", v) }

    /** Phone camera horizontal FOV (Pixel 7 Pro main camera is about 74°). */
    var phoneCameraHfovDeg: Float
        get() = p.getFloat("phoneHfov", 74f)
        set(v) = p.edit { putFloat("phoneHfov", v) }

    var replayRealtime: Boolean
        get() = p.getBoolean("replayRealtime", true)
        set(v) = p.edit { putBoolean("replayRealtime", v) }

    var speak: Boolean
        get() = p.getBoolean("speak", true)
        set(v) = p.edit { putBoolean("speak", v) }

    /** OCR runs per frame; each costs ~20-60 ms on a Pixel 7 Pro. */
    var ocrBudget: Int
        get() = p.getInt("ocrBudget", 3)
        set(v) = p.edit { putInt("ocrBudget", v) }

    /** Give up on one OCR call after this long (Pixel: ~50 ms typical; emulators need seconds). */
    var ocrTimeoutMs: Long
        get() = p.getLong("ocrTimeoutMs", 2500)
        set(v) = p.edit { putLong("ocrTimeoutMs", v) }

    var saveClips: Boolean
        get() = p.getBoolean("saveClips", true)
        set(v) = p.edit { putBoolean("saveClips", v) }

    /** Use the GPU delegate for the detector (falls back to CPU if it fails). */
    var useGpu: Boolean
        get() = p.getBoolean("useGpu", true)
        set(v) = p.edit { putBoolean("useGpu", v) }

    var detectorThreshold: Float
        get() = p.getFloat("detThreshold", 0.30f)
        set(v) = p.edit { putFloat("detThreshold", v) }
}
