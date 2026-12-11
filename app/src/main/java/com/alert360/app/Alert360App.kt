package com.alert360.app

import android.app.Application
import android.util.Log
import com.alert360.app.source.Insta360Support

class Alert360App : Application() {
    override fun onCreate() {
        super.onCreate()
        runCatching { Insta360Support.init(this) }.onFailure { Log.e("Alert360", "Insta360 SDK init failed", it) }
    }
}
