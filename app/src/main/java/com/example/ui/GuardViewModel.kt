package com.example.ui

import android.app.Application
import android.content.SharedPreferences
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.PrefsManager
import com.example.data.TileTarget
import com.example.receiver.AutomationScheduler
import com.example.service.ConnectivityGuardService
import com.example.util.PermissionStatus
import com.example.util.PermissionUtils
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

data class GuardUiState(
    val permissions: PermissionStatus = PermissionStatus(),
    val isMasterEnabled: Boolean = false,
    val hotspotGuardEnabled: Boolean = true,
    val mobileDataGuardEnabled: Boolean = true,
    val airplaneGuardEnabled: Boolean = true,
    val hotspotDelayMinutes: Float = PrefsManager.DEFAULT_HOTSPOT_DELAY_MIN,
    val mobileDataDelayMinutes: Float = PrefsManager.DEFAULT_MOBILE_DATA_DELAY_MIN,
    val airplaneDelayMinutes: Float = PrefsManager.DEFAULT_AIRPLANE_DELAY_MIN,
    val isCalibrated: Boolean = false,
    val isCalibrating: Boolean = false,
    val highlightMissingPermissions: Boolean = false
) {
    val isConnected: Boolean
        get() = permissions.allGranted && isMasterEnabled
}

class GuardViewModel(application: Application) : AndroidViewModel(application) {

    private val prefs = PrefsManager(application)
    private var highlightJob: Job? = null

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == PrefsManager.KEY_CALIBRATED_AT) {
            _uiState.update { it.copy(isCalibrated = prefs.isCalibrated()) }
        }
    }

    private val _uiState = MutableStateFlow(loadInitialState())
    val uiState: StateFlow<GuardUiState> = _uiState.asStateFlow()

    init {
        prefs.registerListener(prefsListener)
    }

    override fun onCleared() {
        prefs.unregisterListener(prefsListener)
        super.onCleared()
    }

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
            hotspotGuardEnabled = prefs.isHotspotGuardEnabled(),
            mobileDataGuardEnabled = prefs.isMobileDataGuardEnabled(),
            airplaneGuardEnabled = prefs.isAirplaneGuardEnabled(),
            hotspotDelayMinutes = prefs.getHotspotDelayMinutes(),
            mobileDataDelayMinutes = prefs.getMobileDataDelayMinutes(),
            airplaneDelayMinutes = prefs.getAirplaneDelayMinutes(),
            isCalibrated = prefs.isCalibrated()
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
                hotspotGuardEnabled = prefs.isHotspotGuardEnabled(),
                mobileDataGuardEnabled = prefs.isMobileDataGuardEnabled(),
                airplaneGuardEnabled = prefs.isAirplaneGuardEnabled(),
                isCalibrated = prefs.isCalibrated(),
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

    fun onHotspotGuardToggleChanged(enabled: Boolean) {
        val ctx = getApplication<Application>()
        prefs.setHotspotGuardEnabled(enabled)
        AutomationScheduler.onFeatureGuardToggled(ctx, TileTarget.HOTSPOT, enabled)
        _uiState.update { it.copy(hotspotGuardEnabled = enabled) }
    }

    fun onMobileDataGuardToggleChanged(enabled: Boolean) {
        val ctx = getApplication<Application>()
        prefs.setMobileDataGuardEnabled(enabled)
        AutomationScheduler.onFeatureGuardToggled(ctx, TileTarget.MOBILE_DATA, enabled)
        _uiState.update { it.copy(mobileDataGuardEnabled = enabled) }
    }

    fun onAirplaneGuardToggleChanged(enabled: Boolean) {
        val ctx = getApplication<Application>()
        prefs.setAirplaneGuardEnabled(enabled)
        AutomationScheduler.onFeatureGuardToggled(ctx, TileTarget.AIRPLANE_MODE, enabled)
        _uiState.update { it.copy(airplaneGuardEnabled = enabled) }
    }

    fun onCalibrateTilesClicked() {
        val ctx = getApplication<Application>()
        val perms = PermissionUtils.getPermissionStatus(ctx)
        val service = ConnectivityGuardService.instance

        if (!perms.accessibilityEnabled || service == null) {
            _uiState.update {
                it.copy(
                    permissions = perms,
                    highlightMissingPermissions = true
                )
            }
            triggerHighlightReset()
            return
        }

        if (_uiState.value.isCalibrating) return

        _uiState.update { it.copy(isCalibrating = true) }
        service.calibrateQuickSettings {
            _uiState.update { state ->
                state.copy(
                    isCalibrating = false,
                    isCalibrated = prefs.isCalibrated()
                )
            }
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
        val halfSteps = (current * 2f).roundToInt()
        val nextHalfSteps = if (direction > 0) halfSteps + 1 else halfSteps - 1
        return (nextHalfSteps * 0.5f).coerceIn(0.5f, PrefsManager.MAX_DELAY_MINUTES)
    }

    private fun clampRounded(minutes: Float): Float {
        val clamped = minutes.coerceIn(PrefsManager.MIN_DELAY_MINUTES, PrefsManager.MAX_DELAY_MINUTES)
        return (clamped * 100f).roundToInt() / 100f
    }
}
