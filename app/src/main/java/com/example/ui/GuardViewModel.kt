package com.example.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.PrefsManager
import com.example.receiver.AutomationScheduler
import com.example.util.PermissionStatus
import com.example.util.PermissionUtils
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

data class GuardUiState(
    val permissions: PermissionStatus = PermissionStatus(),
    val isMasterEnabled: Boolean = false,
    val hotspotDelayMinutes: Float = PrefsManager.DEFAULT_HOTSPOT_DELAY_MIN,
    val mobileDataDelayMinutes: Float = PrefsManager.DEFAULT_MOBILE_DATA_DELAY_MIN,
    val airplaneDelayMinutes: Float = PrefsManager.DEFAULT_AIRPLANE_DELAY_MIN,
    val highlightMissingPermissions: Boolean = false
) {
    val isConnected: Boolean
        get() = permissions.allGranted && isMasterEnabled
}

class GuardViewModel(application: Application) : AndroidViewModel(application) {

    private val prefs = PrefsManager(application)
    private var highlightJob: Job? = null

    private val _uiState = MutableStateFlow(loadInitialState())
    val uiState: StateFlow<GuardUiState> = _uiState.asStateFlow()

    private fun loadInitialState(): GuardUiState {
        val ctx = getApplication<Application>()
        val perms = PermissionUtils.getPermissionStatus(ctx)
        var master = prefs.isMasterEnabled()
        if (master && !perms.allGranted) {
            master = false
            prefs.setMasterEnabled(false)
            AutomationScheduler.onMasterToggleChanged(ctx, false)
        }
        return GuardUiState(
            permissions = perms,
            isMasterEnabled = master,
            hotspotDelayMinutes = prefs.getHotspotDelayMinutes(),
            mobileDataDelayMinutes = prefs.getMobileDataDelayMinutes(),
            airplaneDelayMinutes = prefs.getAirplaneDelayMinutes()
        )
    }

    fun refreshPermissions() {
        val ctx = getApplication<Application>()
        val perms = PermissionUtils.getPermissionStatus(ctx)
        val savedMaster = prefs.isMasterEnabled()
        val effectiveMaster = savedMaster && perms.allGranted
        if (savedMaster && !perms.allGranted) {
            prefs.setMasterEnabled(false)
            AutomationScheduler.onMasterToggleChanged(ctx, false)
        }
        _uiState.update { state ->
            state.copy(
                permissions = perms,
                isMasterEnabled = effectiveMaster,
                highlightMissingPermissions = if (perms.allGranted) false else state.highlightMissingPermissions
            )
        }
    }

    fun onMasterToggleChanged(requestedEnabled: Boolean) {
        val ctx = getApplication<Application>()
        val perms = PermissionUtils.getPermissionStatus(ctx)

        if (requestedEnabled && !perms.allGranted) {
            _uiState.update {
                it.copy(
                    permissions = perms,
                    isMasterEnabled = false,
                    highlightMissingPermissions = true
                )
            }
            triggerHighlightReset()
            return
        }

        prefs.setMasterEnabled(requestedEnabled)
        AutomationScheduler.onMasterToggleChanged(ctx, requestedEnabled)
        _uiState.update {
            it.copy(
                permissions = perms,
                isMasterEnabled = requestedEnabled,
                highlightMissingPermissions = false
            )
        }
    }

    private fun triggerHighlightReset() {
        highlightJob?.cancel()
        highlightJob = viewModelScope.launch {
            delay(1600L)
            _uiState.update { it.copy(highlightMissingPermissions = false) }
        }
    }

    fun stepHotspotDelay(direction: Int) {
        setHotspotDelay(stepValue(_uiState.value.hotspotDelayMinutes, direction))
    }

    fun setHotspotDelay(minutes: Float) {
        val clamped = clampRounded(minutes)
        prefs.setHotspotDelayMinutes(clamped)
        _uiState.update { it.copy(hotspotDelayMinutes = clamped) }
    }

    fun stepMobileDataDelay(direction: Int) {
        setMobileDataDelay(stepValue(_uiState.value.mobileDataDelayMinutes, direction))
    }

    fun setMobileDataDelay(minutes: Float) {
        val clamped = clampRounded(minutes)
        prefs.setMobileDataDelayMinutes(clamped)
        _uiState.update { it.copy(mobileDataDelayMinutes = clamped) }
    }

    fun stepAirplaneDelay(direction: Int) {
        setAirplaneDelay(stepValue(_uiState.value.airplaneDelayMinutes, direction))
    }

    fun setAirplaneDelay(minutes: Float) {
        val clamped = clampRounded(minutes)
        prefs.setAirplaneDelayMinutes(clamped)
        _uiState.update { it.copy(airplaneDelayMinutes = clamped) }
    }

    private fun stepValue(current: Float, direction: Int): Float {
        return if (direction > 0) {
            when {
                current < 1.0f -> 1.0f
                else -> (floor(current) + 1.0f).coerceAtMost(PrefsManager.MAX_DELAY_MINUTES)
            }
        } else {
            when {
                current <= 0.5f -> 0.5f
                current <= 1.0f -> 0.5f
                else -> (ceil(current) - 1.0f).coerceAtLeast(0.5f)
            }
        }
    }

    private fun clampRounded(minutes: Float): Float {
        val clamped = minutes.coerceIn(PrefsManager.MIN_DELAY_MINUTES, PrefsManager.MAX_DELAY_MINUTES)
        return (clamped * 100f).roundToInt() / 100f
    }
}
