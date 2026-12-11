package com.alert360.app.source

import android.app.Application
import android.content.Context
import com.alert360.app.Settings

/**
 * Placeholder used by the `oss` build, which is compiled without the
 * proprietary Insta360 CameraSDK. Build the `insta360` flavor to get the
 * real USB source (see docs/INSTA360_SDK.md).
 */
object Insta360Support {
    const val AVAILABLE = false
    fun init(app: Application) {}
    fun createSource(context: Context, settings: Settings): FrameSource = object : FrameSource {
        override fun start(sink: FrameSink) {
            sink.onError(
                "This build has no Insta360 SDK. Use 'Replay a video file' with an .insv/.lrv, " +
                    "'USB webcam', or build the insta360 flavor (docs/INSTA360_SDK.md).",
            )
            sink.onEnded()
        }

        override fun stop() {}
    }
}
