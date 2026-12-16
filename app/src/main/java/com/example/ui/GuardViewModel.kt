package com.example.ui

import android.app.Application
import android.content.SharedPreferences
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.PrefsManager
import com.example.data.ScheduleConfig
import com.example.data.ScheduleOverrideMode
import com.example.data.TileTarget
import com.example.p2p.P2PBridgeManager
import com.example.p2p.PeerDeviceState
import com.example.p2p.PeerTransport
import com.example.receiver.AutomationScheduler
import com.example.receiver.ScheduleManager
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
import org.json.JSONObject
import kotlin.math.roundToInt

enum class AppTab {
    GUARD,
    ADMIN
}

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
    val highlightMissingPermissions: Boolean = false,
    val scheduleConfig: ScheduleConfig = ScheduleConfig()
) {
    val isConnected: Boolean
        get() = permissions.allGranted && isMasterEnabled
}

data class AdminUiState(
    val isUnlocked: Boolean = false,
    val pinError: Boolean = false,
    val selectedDeviceId: String = "",
    val devices: List<PeerDeviceState> = emptyList(),
    val selectedDevice: PeerDeviceState? = null,
    val bridgeRoomCode: String = PrefsManager.DEFAULT_P2P_ROOM_CODE,
    val localDeviceName: String = "",
    val remoteBusy: Boolean = false,
    val remoteError: String? = null
)

class GuardViewModel(application: Application) : AndroidViewModel(application) {

    private val prefs = PrefsManager(application)
    private var highlightJob: Job? = null

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        syncFromLocalPrefs()
    }

    private val _uiState = MutableStateFlow(loadInitialGuardState())
    val uiState: StateFlow<GuardUiState> = _uiState.asStateFlow()

    private val _adminState = MutableStateFlow(loadInitialAdminState())
    val adminState: StateFlow<AdminUiState> = _adminState.asStateFlow()

    init {
        prefs.registerListener(prefsListener)
        viewModelScope.launch {
            P2PBridgeManager.peers.collect { remotePeers ->
                rebuildDeviceList(remotePeers)
            }
        }
    }

    override fun onCleared() {
        prefs.unregisterListener(prefsListener)
        super.onCleared()
    }

    private fun loadInitialGuardState(): GuardUiState {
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
            isCalibrated = prefs.isCalibrated(),
            scheduleConfig = prefs.getScheduleConfig()
        )
    }

    private fun loadInitialAdminState(): AdminUiState {
        val ctx = getApplication<Application>()
        val local = P2PBridgeManager.buildLocalPeerState(ctx)
        return AdminUiState(
            isUnlocked = false,
            selectedDeviceId = local.deviceId,
            devices = listOf(local),
            selectedDevice = local,
            bridgeRoomCode = prefs.getP2pRoomCode(),
            localDeviceName = prefs.getDeviceName()
        )
    }

    private fun syncFromLocalPrefs() {
        val ctx = getApplication<Application>()
        val perms = PermissionUtils.getPermissionStatus(ctx)
        val effectiveMaster = prefs.isMasterEnabled() && perms.allGranted
        _uiState.update { state ->
            state.copy(
                permissions = perms,
                isMasterEnabled = effectiveMaster,
                hotspotGuardEnabled = prefs.isHotspotGuardEnabled(),
                mobileDataGuardEnabled = prefs.isMobileDataGuardEnabled(),
                airplaneGuardEnabled = prefs.isAirplaneGuardEnabled(),
                hotspotDelayMinutes = prefs.getHotspotDelayMinutes(),
                mobileDataDelayMinutes = prefs.getMobileDataDelayMinutes(),
                airplaneDelayMinutes = prefs.getAirplaneDelayMinutes(),
                isCalibrated = prefs.isCalibrated(),
                scheduleConfig = prefs.getScheduleConfig()
            )
        }
        rebuildDeviceList(P2PBridgeManager.peers.value)
    }

    private fun rebuildDeviceList(remotePeers: List<PeerDeviceState>) {
        val ctx = getApplication<Application>()
        val local = P2PBridgeManager.buildLocalPeerState(ctx)
        val merged = listOf(local) + remotePeers.filter { it.deviceId != local.deviceId }
        _adminState.update { state ->
            val currentSelectedId = state.selectedDeviceId.ifBlank { local.deviceId }
            val resolvedSelected = merged.find { it.deviceId == currentSelectedId } ?: local
            state.copy(
                selectedDeviceId = resolvedSelected.deviceId,
                devices = merged,
                selectedDevice = resolvedSelected,
                bridgeRoomCode = prefs.getP2pRoomCode(),
                localDeviceName = prefs.getDeviceName()
            )
        }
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
                hotspotDelayMinutes = prefs.getHotspotDelayMinutes(),
                mobileDataDelayMinutes = prefs.getMobileDataDelayMinutes(),
                airplaneDelayMinutes = prefs.getAirplaneDelayMinutes(),
                isCalibrated = prefs.isCalibrated(),
                scheduleConfig = prefs.getScheduleConfig(),
                highlightMissingPermissions = if (perms.allGranted) false else state.highlightMissingPermissions
            )
        }
        rebuildDeviceList(P2PBridgeManager.peers.value)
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

        prefs.setScheduleOverrideMode(ScheduleOverrideMode.NONE)
        prefs.setMasterEnabled(requestedEnabled)
        AutomationScheduler.onMasterToggleChanged(ctx, requestedEnabled)
        _uiState.update {
            it.copy(
                permissions = perms,
                isMasterEnabled = requestedEnabled,
                highlightMissingPermissions = false,
                scheduleConfig = prefs.getScheduleConfig()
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
            rebuildDeviceList(P2PBridgeManager.peers.value)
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

    // -------------------------------------------------------------------------
    // Admin Panel + Live P2P Control
    // -------------------------------------------------------------------------

    fun unlockAdmin(pin: String) {
        if (prefs.verifyAdminPin(pin)) {
            _adminState.update { it.copy(isUnlocked = true, pinError = false, remoteError = null) }
            P2PBridgeManager.refreshPeers()
        } else {
            _adminState.update { it.copy(isUnlocked = false, pinError = true) }
        }
    }

    fun lockAdmin() {
        _adminState.update { it.copy(isUnlocked = false, pinError = false) }
    }

    fun selectAdminDevice(deviceId: String) {
        val target = _adminState.value.devices.find { it.deviceId == deviceId } ?: return
        _adminState.update {
            it.copy(
                selectedDeviceId = target.deviceId,
                selectedDevice = target,
                remoteError = null,
                remoteBusy = target.transport != PeerTransport.LOCAL
            )
        }
        if (target.transport != PeerTransport.LOCAL) {
            P2PBridgeManager.fetchPeerState(target, prefs.getAdminPin()) { fresh ->
                _adminState.update { state ->
                    state.copy(
                        remoteBusy = false,
                        remoteError = if (fresh == null) "Could not refresh ${target.deviceName}" else null
                    )
                }
            }
        }
    }

    fun refreshAdminPeers() {
        P2PBridgeManager.refreshPeers()
        val selected = _adminState.value.selectedDevice
        if (selected != null && selected.transport != PeerTransport.LOCAL) {
            _adminState.update { it.copy(remoteBusy = true, remoteError = null) }
            P2PBridgeManager.fetchPeerState(selected, prefs.getAdminPin()) { fresh ->
                _adminState.update {
                    it.copy(
                        remoteBusy = false,
                        remoteError = if (fresh == null) "Peer unreachable" else null
                    )
                }
            }
        } else {
            rebuildDeviceList(P2PBridgeManager.peers.value)
        }
    }

    fun updateBridgeSettings(deviceName: String, roomCode: String) {
        prefs.setDeviceName(deviceName)
        prefs.setP2pRoomCode(roomCode)
        P2PBridgeManager.restartRelayForRoomChange()
        rebuildDeviceList(P2PBridgeManager.peers.value)
    }

    fun addManualPeer(address: String) {
        prefs.addManualPeerAddress(address)
        P2PBridgeManager.refreshPeers()
    }

    fun adminForceOnNow() {
        val selected = _adminState.value.selectedDevice ?: return
        if (selected.transport == PeerTransport.LOCAL) {
            val ctx = getApplication<Application>()
            val ok = ScheduleManager.forceTurnOnNow(ctx)
            if (!ok) {
                _adminState.update { it.copy(remoteError = "Grant all permissions first") }
            } else {
                _adminState.update { it.copy(remoteError = null) }
            }
            syncFromLocalPrefs()
        } else {
            sendCommandToSelected("FORCE_ON")
        }
    }

    fun adminForceOffNow() {
        val selected = _adminState.value.selectedDevice ?: return
        if (selected.transport == PeerTransport.LOCAL) {
            ScheduleManager.forceTurnOffNow(getApplication())
            _adminState.update { it.copy(remoteError = null) }
            syncFromLocalPrefs()
        } else {
            sendCommandToSelected("FORCE_OFF")
        }
    }

    fun adminSetFeatureGuard(target: TileTarget, enabled: Boolean) {
        val selected = _adminState.value.selectedDevice ?: return
        if (selected.transport == PeerTransport.LOCAL) {
            when (target) {
                TileTarget.HOTSPOT -> onHotspotGuardToggleChanged(enabled)
                TileTarget.MOBILE_DATA -> onMobileDataGuardToggleChanged(enabled)
                TileTarget.AIRPLANE_MODE -> onAirplaneGuardToggleChanged(enabled)
            }
            rebuildDeviceList(P2PBridgeManager.peers.value)
        } else {
            val key = when (target) {
                TileTarget.HOTSPOT -> "hotspot"
                TileTarget.MOBILE_DATA -> "mobileData"
                TileTarget.AIRPLANE_MODE -> "airplane"
            }
            sendCommandToSelected("SET_FEATURE_GUARDS", JSONObject().put(key, enabled))
        }
    }

    fun adminStepDelay(target: TileTarget, direction: Int) {
        val selected = _adminState.value.selectedDevice ?: return
        val current = when (target) {
            TileTarget.HOTSPOT -> selected.hotspotDelayMinutes
            TileTarget.MOBILE_DATA -> selected.mobileDataDelayMinutes
            TileTarget.AIRPLANE_MODE -> selected.airplaneDelayMinutes
        }
        adminSetDelay(target, stepValue(current, direction))
    }

    fun adminSetDelay(target: TileTarget, minutes: Float) {
        val clamped = clampRounded(minutes)
        val selected = _adminState.value.selectedDevice ?: return
        if (selected.transport == PeerTransport.LOCAL) {
            when (target) {
                TileTarget.HOTSPOT -> setHotspotDelay(clamped)
                TileTarget.MOBILE_DATA -> setMobileDataDelay(clamped)
                TileTarget.AIRPLANE_MODE -> setAirplaneDelay(clamped)
            }
            rebuildDeviceList(P2PBridgeManager.peers.value)
        } else {
            val key = when (target) {
                TileTarget.HOTSPOT -> "hotspotMin"
                TileTarget.MOBILE_DATA -> "mobileDataMin"
                TileTarget.AIRPLANE_MODE -> "airplaneMin"
            }
            sendCommandToSelected("SET_TIMERS", JSONObject().put(key, clamped.toDouble()))
        }
    }

    fun adminUpdateSchedule(enabled: Boolean, offMinutes: Int, onMinutes: Int) {
        val selected = _adminState.value.selectedDevice ?: return
        if (selected.transport == PeerTransport.LOCAL) {
            ScheduleManager.updateSchedule(
                getApplication(),
                ScheduleConfig(
                    enabled = enabled,
                    offMinutesOfDay = offMinutes.coerceIn(0, 1439),
                    onMinutesOfDay = onMinutes.coerceIn(0, 1439)
                )
            )
            syncFromLocalPrefs()
        } else {
            val payload = JSONObject()
                .put("enabled", enabled)
                .put("offMinutes", offMinutes.coerceIn(0, 1439))
                .put("onMinutes", onMinutes.coerceIn(0, 1439))
            sendCommandToSelected("SET_SCHEDULE", payload)
        }
    }

    fun adminCalibrateSelectedDevice() {
        val selected = _adminState.value.selectedDevice ?: return
        if (selected.transport == PeerTransport.LOCAL) {
            onCalibrateTilesClicked()
        } else {
            sendCommandToSelected("CALIBRATE")
        }
    }

    fun adminUpdatePin(newPin: String) {
        if (newPin.trim().length >= 4) {
            prefs.setAdminPin(newPin)
            P2PBridgeManager.restartRelayForRoomChange()
        }
    }

    private fun sendCommandToSelected(command: String, payload: JSONObject = JSONObject()) {
        val selected = _adminState.value.selectedDevice ?: return
        _adminState.update { it.copy(remoteBusy = true, remoteError = null) }
        P2PBridgeManager.sendRemoteCommand(
            peer = selected,
            pin = prefs.getAdminPin(),
            command = command,
            payload = payload
        ) { updated, err ->
            _adminState.update { state ->
                state.copy(
                    remoteBusy = false,
                    remoteError = err,
                    selectedDevice = updated ?: state.selectedDevice
                )
            }
        }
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
