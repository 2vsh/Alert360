package com.alert360.app.ui

import android.content.Intent
import android.os.Bundle
import android.widget.ArrayAdapter
import android.widget.ListView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import com.alert360.app.alert.SessionLog
import org.json.JSONObject
import java.io.File

/**
 * Lists alerts from past sessions (newest first). Tap one to open its clip,
 * or its snapshot when there is no clip.
 */
class AlertsActivity : AppCompatActivity() {
    private data class Row(val label: String, val file: File?)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val list = ListView(this)
        setContentView(list)
        val rows = mutableListOf<Row>()
        val root = SessionLog.sessionsRoot(this)
        root?.listFiles()?.filter { it.isDirectory }?.sortedByDescending { it.name }?.forEach { dir ->
            val alerts = File(dir, "alerts.jsonl")
            if (!alerts.exists()) return@forEach
            alerts.readLines().filter { it.isNotBlank() }.reversed().forEach { line ->
                runCatching {
                    val j = JSONObject(line)
                    val media = if (j.has("media_time_ms")) " @" + j.getLong("media_time_ms") / 1000 + "s" else ""
                    val clip = j.optString("clip").takeIf { it.isNotEmpty() }?.let { File(dir, it) }?.takeIf { it.exists() }
                    val snap = j.optString("snapshot").takeIf { it.isNotEmpty() }?.let { File(dir, it) }?.takeIf { it.exists() }
                    rows += Row("${dir.name}$media  ${j.getString("spoken")}\n${j.optJSONArray("reasons")?.join("; ")}", clip ?: snap)
                }
            }
        }
        if (rows.isEmpty()) rows += Row("No alerts recorded yet.\nSessions are saved in ${root?.absolutePath}", null)
        list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, rows.map { it.label })
        list.setOnItemClickListener { _, _, pos, _ ->
            val f = rows[pos].file ?: return@setOnItemClickListener
            val uri = FileProvider.getUriForFile(this, "$packageName.files", f)
            val type = if (f.extension == "mp4") "video/mp4" else "image/jpeg"
            runCatching {
                startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            }
        }
    }
}
