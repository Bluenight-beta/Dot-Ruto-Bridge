package com.rosan.ruto.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rosan.ruto.device.DeviceManager
import com.rosan.ruto.dot.DotShareController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class DisplayItem(
    val displayId: Int,
    val name: String?,
    val uniqueId: String?,
    val logicalWidth: Int,
    val logicalHeight: Int,
    val logicalDensityDpi: Int,
    val isMyDisplay: Boolean
)

data class ScreenListUiState(
    val displays: List<DisplayItem> = emptyList(),
    val isRefreshing: Boolean = false
)

class ScreenListViewModel(private val deviceManager: DeviceManager) : ViewModel() {
    private val _uiState = MutableStateFlow(ScreenListUiState())
    val uiState: StateFlow<ScreenListUiState> = _uiState.asStateFlow()

    private var refreshJob: Job? = null

    init {
        viewModelScope.launch {
            combine(DotShareController.active, DotShareController.releases) { active, _ -> active }
                .collectLatest { active ->
                    if (active == null) loadDisplays(showSpinner = false)
                    else combine(active.session.screen, active.session.preset) { screen, preset -> screen to preset }
                        .collect { loadDisplays(showSpinner = false) }
                }
        }
    }

    fun loadDisplays(showSpinner: Boolean = true) {
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            if (showSpinner) _uiState.update { it.copy(isRefreshing = true) }
            val displayItems = withContext(Dispatchers.IO) {
                runCatching {
                    val manager = deviceManager.getDisplayManager()
                    manager.displays.map { info ->
                        DisplayItem(info.displayId, info.name, info.uniqueId,
                            info.logicalWidth, info.logicalHeight, info.logicalDensityDpi,
                            manager.isMyDisplay(info.displayId))
                    }
                }.getOrNull()
            }
            _uiState.update { it.copy(displays = displayItems ?: it.displays, isRefreshing = false) }
        }
    }

    fun createDisplay(name: String, width: Int, height: Int, density: Int) {
        viewModelScope.launch {
            deviceManager.getDisplayManager().createDisplay(name, width, height, density, null)
            loadDisplays()
        }
    }

    fun release(display: DisplayItem) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                val session = DotShareController.active.value?.session
                if (session?.releaseFromScreenManager(display.displayId, display.uniqueId) == null) {
                    runCatching {
                        val manager = deviceManager.getDisplayManager()
                        if (display.uniqueId != null && manager.isMyDisplay(display.displayId) &&
                            manager.getDisplayInfo(display.displayId).uniqueId == display.uniqueId) {
                            manager.release(display.displayId)
                        }
                    }
                }
            }
            loadDisplays()
        }
    }
}
