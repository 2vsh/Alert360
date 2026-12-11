package com.alert360.app.alert

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper

/** Latest GPS fix, for alert positions and our own speed (used to word "parked"/"oncoming"). */
class LocationTracker(context: Context) : LocationListener {
    private val lm = context.getSystemService(LocationManager::class.java)
    @Volatile var last: Location? = null; private set

    @SuppressLint("MissingPermission")
    fun start(): Boolean = runCatching {
        lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, this, Looper.getMainLooper())
        true
    }.getOrDefault(false)

    fun stop() = runCatching { lm.removeUpdates(this) }

    override fun onLocationChanged(location: Location) {
        last = location
    }

    /** Speed in m/s if the fix is fresh (< 3 s old). */
    fun speedMps(): Double? = last?.takeIf { it.hasSpeed() && System.currentTimeMillis() - it.time < 3000 }?.speed?.toDouble()
}
