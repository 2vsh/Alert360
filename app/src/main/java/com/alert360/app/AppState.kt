package com.alert360.app

import android.graphics.Bitmap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/** What the UI shows. Written by the service/pipeline, observed by MainActivity. */
data class UiState(
    val running: Boolean = false,
    val status: String = "Idle",
    val source: String = "",
    val stats: String = "",
    val preview: Bitmap? = null,
    val recentAlerts: List<String> = emptyList(),
    val sessionDir: String? = null,
)

object AppState {
    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state

    fun update(f: (UiState) -> UiState) = _state.update(f)
    fun status(s: String) = update { it.copy(status = s) }
    fun addAlert(line: String) = update { it.copy(recentAlerts = (listOf(line) + it.recentAlerts).take(30)) }
}
