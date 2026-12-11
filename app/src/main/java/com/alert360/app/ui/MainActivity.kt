package com.alert360.app.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.alert360.app.AlertService
import com.alert360.app.AppState
import com.alert360.app.BuildConfig
import com.alert360.app.LayoutType
import com.alert360.app.Settings
import com.alert360.app.SourceType
import com.alert360.app.alert.Announcer
import com.alert360.app.databinding.ActivityMainBinding
import com.alert360.app.source.Insta360Support
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {
    private lateinit var b: ActivityMainBinding
    private lateinit var settings: Settings
    private val announcer by lazy { Announcer(this) }

    private val pickVideo = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            settings.videoUri = uri.toString()
            b.fileLabel.text = uri.lastPathSegment
        }
    }

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { start() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)
        settings = Settings(this)

        val sources = SourceType.entries
        b.sourceSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, sources.map { it.label })
        b.sourceSpinner.setSelection(sources.indexOf(settings.source))
        b.sourceSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                settings.source = sources[pos]
                val file = sources[pos] == SourceType.VIDEO_FILE
                b.pickFile.visibility = if (file) View.VISIBLE else View.GONE
                b.fileLabel.visibility = if (file) View.VISIBLE else View.GONE
                b.realtime.visibility = if (file) View.VISIBLE else View.GONE
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        val layouts = LayoutType.entries
        b.layoutSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, layouts.map { it.label })
        b.layoutSpinner.setSelection(layouts.indexOf(settings.layout))
        b.layoutSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) { settings.layout = layouts[pos] }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }

        b.fileLabel.text = settings.videoUri?.let { Uri.parse(it).lastPathSegment } ?: "No file picked"
        b.pickFile.setOnClickListener { pickVideo.launch(arrayOf("video/*", "application/octet-stream", "*/*")) }

        b.frontFirst.isChecked = settings.frontIsFirstLens
        b.frontFirst.setOnCheckedChangeListener { _, c -> settings.frontIsFirstLens = c }
        b.realtime.isChecked = settings.replayRealtime
        b.realtime.setOnCheckedChangeListener { _, c -> settings.replayRealtime = c }
        b.speak.isChecked = settings.speak
        b.speak.setOnCheckedChangeListener { _, c -> settings.speak = c }
        b.saveClips.isChecked = settings.saveClips
        b.saveClips.setOnCheckedChangeListener { _, c -> settings.saveClips = c }
        b.gpu.isChecked = settings.useGpu
        b.gpu.setOnCheckedChangeListener { _, c -> settings.useGpu = c }
        b.mountYaw.setText(settings.mountYawDeg.toString())
        b.mountYaw.doAfterTextChanged { t -> t?.toString()?.toFloatOrNull()?.let { settings.mountYawDeg = it } }

        b.startStop.setOnClickListener {
            if (AppState.state.value.running) AlertService.stop(this) else requestPermissionsThenStart()
        }
        b.testAlert.setOnClickListener { announcer.say("Marked police vehicle, right shoulder") }
        b.openLog.setOnClickListener { startActivity(Intent(this, AlertsActivity::class.java)) }
        b.buildInfo.text = "v${BuildConfig.VERSION_NAME} (${BuildConfig.FLAVOR}) · Insta360 SDK ${if (Insta360Support.AVAILABLE) "included" else "not included"}"

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                AppState.state.collect { s ->
                    b.status.text = if (s.source.isNotEmpty()) "${s.status}\n${s.source}" else s.status
                    b.stats.text = s.stats
                    b.startStop.text = if (s.running) "Stop" else "Start"
                    s.preview?.let { b.preview.setImageBitmap(it) }
                    b.alerts.text = if (s.recentAlerts.isEmpty()) "No alerts yet" else s.recentAlerts.joinToString("\n")
                }
            }
        }
    }

    private fun requestPermissionsThenStart() {
        val wanted = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION)
        if (settings.source == SourceType.PHONE_CAMERA || settings.source == SourceType.USB_WEBCAM) wanted += Manifest.permission.CAMERA
        if (Build.VERSION.SDK_INT >= 33) wanted += Manifest.permission.POST_NOTIFICATIONS
        val missing = wanted.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) start() else permissions.launch(missing.toTypedArray())
    }

    private fun start() {
        val needsCamera = settings.source == SourceType.PHONE_CAMERA || settings.source == SourceType.USB_WEBCAM
        if (needsCamera && ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            AppState.status("Camera permission is needed for this source")
            return
        }
        AlertService.start(this)
    }

    override fun onDestroy() {
        if (!AppState.state.value.running) announcer.shutdown()
        super.onDestroy()
    }
}
