package com.example.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AdminPanelSettings
import androidx.compose.material.icons.rounded.AirplanemodeActive
import androidx.compose.material.icons.rounded.CellTower
import androidx.compose.material.icons.rounded.CenterFocusWeak
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.WifiTethering
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.ScheduleOverrideMode
import com.example.data.TileTarget
import com.example.p2p.PeerDeviceState
import com.example.p2p.PeerTransport
import com.example.receiver.ScheduleManager
import com.example.ui.theme.GuardBackground
import com.example.ui.theme.GuardBorder
import com.example.ui.theme.GuardEmerald
import com.example.ui.theme.GuardEmeraldMuted
import com.example.ui.theme.GuardMuted
import com.example.ui.theme.GuardRed
import com.example.ui.theme.GuardRedMuted
import com.example.ui.theme.GuardSurface
import com.example.ui.theme.GuardSurfaceElevated
import com.example.ui.theme.GuardTextPrimary
import com.example.ui.theme.GuardTextSecondary
import java.util.Locale
import kotlin.math.abs

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AdminPanelScreen(
    adminState: AdminUiState,
    isCalibrating: Boolean,
    onUnlock: (String) -> Unit,
    onLock: () -> Unit,
    onSelectDevice: (String) -> Unit,
    onRefreshPeers: () -> Unit,
    onUpdateBridgeSettings: (String, String) -> Unit,
    onAddManualPeer: (String) -> Unit,
    onForceOnNow: () -> Unit,
    onForceOffNow: () -> Unit,
    onSetFeatureGuard: (TileTarget, Boolean) -> Unit,
    onStepDelay: (TileTarget, Int) -> Unit,
    onUpdateSchedule: (Boolean, Int, Int) -> Unit,
    onCalibrateSelected: () -> Unit,
    onUpdatePin: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    if (!adminState.isUnlocked) {
        AdminPinGate(
            pinError = adminState.pinError,
            onUnlock = onUnlock,
            modifier = modifier
        )
        return
    }

    val selected = adminState.selectedDevice ?: adminState.devices.firstOrNull()
    var showBridgeDialog by remember { mutableStateOf(false) }
    var showAddIpDialog by remember { mutableStateOf(false) }
    var showChangePinDialog by remember { mutableStateOf(false) }
    var editingOffTime by remember { mutableStateOf(false) }
    var editingOnTime by remember { mutableStateOf(false) }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(GuardBackground),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 560.dp)
                .padding(horizontal = 20.dp, vertical = 14.dp)
                .testTag("admin_lazy_column"),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AdminPanelSettings,
                            contentDescription = null,
                            tint = GuardEmerald,
                            modifier = Modifier.size(24.dp)
                        )
                        Text(
                            text = stringResource(R.string.nav_admin),
                            style = MaterialTheme.typography.titleLarge,
                            color = GuardTextPrimary
                        )
                        if (adminState.remoteBusy) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = GuardEmerald
                            )
                        }
                    }

                    OutlinedButton(
                        onClick = onLock,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("admin_lock_button"),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, GuardBorder),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = GuardTextSecondary)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Lock,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.admin_lock))
                    }
                }
            }

            // 1. P2P Device Selector Dropdown & Bridge Controls
            item {
                AdminSectionCard(title = stringResource(R.string.admin_section_bridge)) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        PeerDeviceDropdown(
                            devices = adminState.devices,
                            selected = selected,
                            onSelectDevice = onSelectDevice
                        )

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = onRefreshPeers,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("refresh_peers_button"),
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, GuardBorder)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.admin_refresh_peers), color = GuardTextPrimary)
                            }

                            OutlinedButton(
                                onClick = { showBridgeDialog = true },
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("bridge_room_button"),
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, GuardBorder)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Lan,
                                    contentDescription = null,
                                    tint = GuardEmerald,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Code: ${adminState.bridgeRoomCode}", color = GuardTextPrimary)
                            }

                            OutlinedButton(
                                onClick = { showAddIpDialog = true },
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("add_ip_button"),
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, GuardBorder)
                            ) {
                                Text(stringResource(R.string.admin_add_ip), color = GuardTextSecondary)
                            }
                        }

                        if (!adminState.remoteError.isNullOrBlank()) {
                            Text(
                                text = adminState.remoteError,
                                style = MaterialTheme.typography.labelMedium,
                                color = GuardRed
                            )
                        }
                    }
                }
            }

            if (selected != null) {
                // 2. Live Remote / Local Controls + AI Status
                item {
                    AdminSectionCard(title = stringResource(R.string.admin_section_live)) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                StatusChip(
                                    label = if (selected.masterEnabled) "Guard ON" else "Guard OFF",
                                    active = selected.masterEnabled
                                )
                                StatusChip(
                                    label = if (selected.isHotspotOn) "Hotspot ON" else "Hotspot OFF",
                                    active = selected.isHotspotOn
                                )
                                StatusChip(
                                    label = if (selected.isMobileDataOn) "Data ON" else "Data OFF",
                                    active = selected.isMobileDataOn
                                )
                                StatusChip(
                                    label = if (selected.isAirplaneOn) "Airplane ON" else "Airplane OFF",
                                    active = !selected.isAirplaneOn
                                )
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Button(
                                    onClick = onForceOnNow,
                                    modifier = Modifier
                                        .weight(1f)
                                        .minimumInteractiveComponentSize()
                                        .testTag("admin_force_on_button"),
                                    shape = RoundedCornerShape(12.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = GuardEmeraldMuted,
                                        contentColor = GuardEmerald
                                    ),
                                    border = BorderStroke(1.dp, GuardEmerald.copy(alpha = 0.45f))
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.PowerSettingsNew,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(stringResource(R.string.admin_turn_on_now))
                                }

                                Button(
                                    onClick = onForceOffNow,
                                    modifier = Modifier
                                        .weight(1f)
                                        .minimumInteractiveComponentSize()
                                        .testTag("admin_force_off_button"),
                                    shape = RoundedCornerShape(12.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = GuardRedMuted,
                                        contentColor = GuardRed
                                    ),
                                    border = BorderStroke(1.dp, GuardRed.copy(alpha = 0.45f))
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.PowerSettingsNew,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(stringResource(R.string.admin_turn_off_now))
                                }
                            }

                            Surface(
                                onClick = onCalibrateSelected,
                                enabled = !isCalibrating && !adminState.remoteBusy,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .minimumInteractiveComponentSize()
                                    .testTag("admin_calibrate_button"),
                                shape = RoundedCornerShape(12.dp),
                                color = GuardSurfaceElevated,
                                border = BorderStroke(1.dp, GuardBorder)
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.CenterFocusWeak,
                                            contentDescription = null,
                                            tint = GuardEmerald,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Text(
                                            text = if (isCalibrating) {
                                                stringResource(R.string.calibrating_tiles)
                                            } else {
                                                stringResource(R.string.admin_run_ai_calibration)
                                            },
                                            style = MaterialTheme.typography.bodyLarge,
                                            color = GuardTextPrimary
                                        )
                                    }
                                    Text(
                                        text = if (selected.isCalibrated) "✓" else "Pending",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (selected.isCalibrated) GuardEmerald else GuardMuted
                                    )
                                }
                            }

                            Text(
                                text = "AI Status: ${selected.lastAiStatus}",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (selected.lastAiStatus.contains("OK")) GuardEmerald else GuardTextSecondary,
                                modifier = Modifier.testTag("admin_ai_status_text")
                            )
                        }
                    }
                }

                // 3. Selected Device Guard Switches & Live Timers
                item {
                    AdminSectionCard(title = stringResource(R.string.section_timers)) {
                        Column {
                            AdminFeatureTimerRow(
                                icon = Icons.Rounded.WifiTethering,
                                label = stringResource(R.string.timer_hotspot),
                                enabled = selected.hotspotGuardEnabled,
                                delayMinutes = selected.hotspotDelayMinutes,
                                tagPrefix = "admin_hotspot",
                                onToggle = { onSetFeatureGuard(TileTarget.HOTSPOT, it) },
                                onStep = { onStepDelay(TileTarget.HOTSPOT, it) }
                            )
                            HorizontalDivider(color = GuardBorder, thickness = 1.dp)
                            AdminFeatureTimerRow(
                                icon = Icons.Rounded.CellTower,
                                label = stringResource(R.string.timer_mobile_data),
                                enabled = selected.mobileDataGuardEnabled,
                                delayMinutes = selected.mobileDataDelayMinutes,
                                tagPrefix = "admin_data",
                                onToggle = { onSetFeatureGuard(TileTarget.MOBILE_DATA, it) },
                                onStep = { onStepDelay(TileTarget.MOBILE_DATA, it) }
                            )
                            HorizontalDivider(color = GuardBorder, thickness = 1.dp)
                            AdminFeatureTimerRow(
                                icon = Icons.Rounded.AirplanemodeActive,
                                label = stringResource(R.string.timer_airplane),
                                enabled = selected.airplaneGuardEnabled,
                                delayMinutes = selected.airplaneDelayMinutes,
                                tagPrefix = "admin_airplane",
                                onToggle = { onSetFeatureGuard(TileTarget.AIRPLANE_MODE, it) },
                                onStep = { onStepDelay(TileTarget.AIRPLANE_MODE, it) }
                            )
                        }
                    }
                }

                // 4. Daily Auto-Schedule (Off Window -> Auto-On)
                item {
                    AdminSectionCard(title = stringResource(R.string.admin_section_schedule)) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Schedule,
                                        contentDescription = null,
                                        tint = if (selected.scheduleEnabled) GuardEmerald else GuardMuted,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Text(
                                        text = stringResource(R.string.admin_daily_schedule),
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = GuardTextPrimary
                                    )
                                }

                                Switch(
                                    checked = selected.scheduleEnabled,
                                    onCheckedChange = { enabled ->
                                        onUpdateSchedule(
                                            enabled,
                                            selected.scheduleOffMinutes,
                                            selected.scheduleOnMinutes
                                        )
                                    },
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("schedule_enabled_switch"),
                                    colors = SwitchDefaults.colors(
                                        checkedThumbColor = GuardBackground,
                                        checkedTrackColor = GuardEmerald,
                                        checkedBorderColor = GuardEmerald,
                                        uncheckedThumbColor = GuardTextSecondary,
                                        uncheckedTrackColor = GuardBackground,
                                        uncheckedBorderColor = GuardBorder
                                    )
                                )
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                TimeWindowTile(
                                    title = stringResource(R.string.admin_off_at),
                                    formattedTime = ScheduleManager.formatTimeOfDay(selected.scheduleOffMinutes),
                                    accent = GuardRed,
                                    testTag = "schedule_off_time_button",
                                    onClick = { editingOffTime = true },
                                    modifier = Modifier.weight(1f)
                                )

                                TimeWindowTile(
                                    title = stringResource(R.string.admin_on_at),
                                    formattedTime = ScheduleManager.formatTimeOfDay(selected.scheduleOnMinutes),
                                    accent = GuardEmerald,
                                    testTag = "schedule_on_time_button",
                                    onClick = { editingOnTime = true },
                                    modifier = Modifier.weight(1f)
                                )
                            }

                            val summaryText = buildString {
                                if (!selected.scheduleEnabled) {
                                    append("Schedule disabled")
                                } else {
                                    append("Off ${ScheduleManager.formatTimeOfDay(selected.scheduleOffMinutes)}")
                                    append(" → On ${ScheduleManager.formatTimeOfDay(selected.scheduleOnMinutes)}")
                                    when (selected.scheduleOverride) {
                                        ScheduleOverrideMode.FORCE_OFF ->
                                            append(" (Manual Off until ${ScheduleManager.formatTimeOfDay(selected.scheduleOnMinutes)})")
                                        ScheduleOverrideMode.FORCE_ON ->
                                            append(" (Manual On override)")
                                        ScheduleOverrideMode.NONE -> Unit
                                    }
                                }
                            }
                            Text(
                                text = summaryText,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (selected.scheduleEnabled) GuardEmerald else GuardMuted,
                                modifier = Modifier.testTag("schedule_summary_text")
                            )
                        }
                    }
                }
            }

            // 5. Simple Admin Security
            item {
                AdminSectionCard(title = stringResource(R.string.admin_section_security)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(R.string.admin_change_pin),
                            style = MaterialTheme.typography.bodyLarge,
                            color = GuardTextPrimary
                        )
                        OutlinedButton(
                            onClick = { showChangePinDialog = true },
                            modifier = Modifier.minimumInteractiveComponentSize(),
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, GuardBorder)
                        ) {
                            Text("Edit PIN", color = GuardEmerald)
                        }
                    }
                }
            }
        }
    }

    if (editingOffTime && selected != null) {
        val state = rememberTimePickerState(
            initialHour = selected.scheduleOffMinutes / 60,
            initialMinute = selected.scheduleOffMinutes % 60,
            is24Hour = false
        )
        AlertDialog(
            onDismissRequest = { editingOffTime = false },
            containerColor = GuardSurface,
            title = { Text(stringResource(R.string.admin_off_at), color = GuardTextPrimary) },
            text = { TimePicker(state = state) },
            confirmButton = {
                TextButton(
                    onClick = {
                        editingOffTime = false
                        val mins = state.hour * 60 + state.minute
                        onUpdateSchedule(selected.scheduleEnabled, mins, selected.scheduleOnMinutes)
                    }
                ) { Text(stringResource(R.string.admin_save), color = GuardEmerald) }
            },
            dismissButton = {
                TextButton(onClick = { editingOffTime = false }) {
                    Text(stringResource(R.string.admin_cancel), color = GuardTextSecondary)
                }
            }
        )
    }

    if (editingOnTime && selected != null) {
        val state = rememberTimePickerState(
            initialHour = selected.scheduleOnMinutes / 60,
            initialMinute = selected.scheduleOnMinutes % 60,
            is24Hour = false
        )
        AlertDialog(
            onDismissRequest = { editingOnTime = false },
            containerColor = GuardSurface,
            title = { Text(stringResource(R.string.admin_on_at), color = GuardTextPrimary) },
            text = { TimePicker(state = state) },
            confirmButton = {
                TextButton(
                    onClick = {
                        editingOnTime = false
                        val mins = state.hour * 60 + state.minute
                        onUpdateSchedule(selected.scheduleEnabled, selected.scheduleOffMinutes, mins)
                    }
                ) { Text(stringResource(R.string.admin_save), color = GuardEmerald) }
            },
            dismissButton = {
                TextButton(onClick = { editingOnTime = false }) {
                    Text(stringResource(R.string.admin_cancel), color = GuardTextSecondary)
                }
            }
        )
    }

    if (showBridgeDialog) {
        var nameInput by remember { mutableStateOf(adminState.localDeviceName) }
        var codeInput by remember { mutableStateOf(adminState.bridgeRoomCode) }
        AlertDialog(
            onDismissRequest = { showBridgeDialog = false },
            containerColor = GuardSurface,
            title = { Text("P2P Bridge Settings", color = GuardTextPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = nameInput,
                        onValueChange = { nameInput = it },
                        label = { Text("Device Name") },
                        singleLine = true,
                        colors = darkFieldColors()
                    )
                    OutlinedTextField(
                        value = codeInput,
                        onValueChange = { codeInput = it },
                        label = { Text(stringResource(R.string.admin_room_code)) },
                        singleLine = true,
                        colors = darkFieldColors()
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showBridgeDialog = false
                        onUpdateBridgeSettings(nameInput, codeInput)
                    }
                ) { Text(stringResource(R.string.admin_save), color = GuardEmerald) }
            },
            dismissButton = {
                TextButton(onClick = { showBridgeDialog = false }) {
                    Text(stringResource(R.string.admin_cancel), color = GuardTextSecondary)
                }
            }
        )
    }

    if (showAddIpDialog) {
        var ipInput by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAddIpDialog = false },
            containerColor = GuardSurface,
            title = { Text(stringResource(R.string.admin_add_ip), color = GuardTextPrimary) },
            text = {
                OutlinedTextField(
                    value = ipInput,
                    onValueChange = { ipInput = it },
                    label = { Text("192.168.43.1") },
                    singleLine = true,
                    colors = darkFieldColors()
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showAddIpDialog = false
                        onAddManualPeer(ipInput)
                    }
                ) { Text(stringResource(R.string.admin_save), color = GuardEmerald) }
            },
            dismissButton = {
                TextButton(onClick = { showAddIpDialog = false }) {
                    Text(stringResource(R.string.admin_cancel), color = GuardTextSecondary)
                }
            }
        )
    }

    if (showChangePinDialog) {
        var newPin by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showChangePinDialog = false },
            containerColor = GuardSurface,
            title = { Text(stringResource(R.string.admin_change_pin), color = GuardTextPrimary) },
            text = {
                OutlinedTextField(
                    value = newPin,
                    onValueChange = { newPin = it.filter { ch -> ch.isDigit() }.take(8) },
                    label = { Text("New PIN (4+ digits)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    visualTransformation = PasswordVisualTransformation(),
                    colors = darkFieldColors()
                )
            },
            confirmButton = {
                TextButton(
                    enabled = newPin.length >= 4,
                    onClick = {
                        showChangePinDialog = false
                        onUpdatePin(newPin)
                    }
                ) { Text(stringResource(R.string.admin_save), color = GuardEmerald) }
            },
            dismissButton = {
                TextButton(onClick = { showChangePinDialog = false }) {
                    Text(stringResource(R.string.admin_cancel), color = GuardTextSecondary)
                }
            }
        )
    }
}

@Composable
private fun AdminPinGate(
    pinError: Boolean,
    onUnlock: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    var pinInput by remember { mutableStateOf("") }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(GuardBackground)
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            modifier = Modifier.widthIn(max = 400.dp).fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            color = GuardSurface,
            border = BorderStroke(1.dp, GuardBorder)
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(GuardEmeraldMuted),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.LockOpen,
                        contentDescription = null,
                        tint = GuardEmerald,
                        modifier = Modifier.size(24.dp)
                    )
                }

                Text(
                    text = stringResource(R.string.admin_access_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = GuardTextPrimary
                )

                OutlinedTextField(
                    value = pinInput,
                    onValueChange = { pinInput = it.filter { ch -> ch.isDigit() }.take(8) },
                    label = { Text(stringResource(R.string.admin_pin_label)) },
                    singleLine = true,
                    isError = pinError,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.NumberPassword,
                        imeAction = ImeAction.Done
                    ),
                    keyboardActions = KeyboardActions(onDone = { onUnlock(pinInput) }),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("admin_pin_input"),
                    colors = darkFieldColors()
                )

                if (pinError) {
                    Text(
                        text = stringResource(R.string.admin_wrong_pin),
                        style = MaterialTheme.typography.labelMedium,
                        color = GuardRed
                    )
                }

                Button(
                    onClick = { onUnlock(pinInput) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .minimumInteractiveComponentSize()
                        .testTag("admin_unlock_button"),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = GuardEmerald,
                        contentColor = GuardBackground
                    )
                ) {
                    Text(stringResource(R.string.admin_unlock))
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PeerDeviceDropdown(
    devices: List<PeerDeviceState>,
    selected: PeerDeviceState?,
    onSelectDevice: (String) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }

    val selectedLabel = if (selected != null) {
        val tag = when (selected.transport) {
            PeerTransport.LOCAL -> "Local"
            PeerTransport.LAN -> "LAN"
            PeerTransport.RELAY -> "P2P Relay"
        }
        "${selected.deviceName} • $tag"
    } else {
        stringResource(R.string.admin_this_device)
    }

    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { expanded = !expanded },
        modifier = Modifier.fillMaxWidth()
    ) {
        OutlinedTextField(
            value = selectedLabel,
            onValueChange = {},
            readOnly = true,
            label = { Text(stringResource(R.string.admin_target_device)) },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Rounded.Devices,
                    contentDescription = null,
                    tint = GuardEmerald
                )
            },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier = Modifier
                .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                .fillMaxWidth()
                .testTag("device_dropdown"),
            colors = darkFieldColors()
        )

        ExposedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            containerColor = GuardSurfaceElevated
        ) {
            devices.forEach { device ->
                val badge = when (device.transport) {
                    PeerTransport.LOCAL -> "Local"
                    PeerTransport.LAN -> "LAN (${device.ipAddress})"
                    PeerTransport.RELAY -> "P2P Relay"
                }
                DropdownMenuItem(
                    text = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(GuardEmerald)
                            )
                            Text(
                                text = "${device.deviceName} • $badge",
                                color = GuardTextPrimary
                            )
                        }
                    },
                    onClick = {
                        expanded = false
                        onSelectDevice(device.deviceId)
                    },
                    modifier = Modifier.testTag("device_option_${device.deviceId}")
                )
            }
        }
    }
}

@Composable
private fun AdminSectionCard(
    title: String,
    content: @Composable () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelSmall,
            color = GuardMuted,
            modifier = Modifier.padding(horizontal = 4.dp)
        )
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = GuardSurface,
            border = BorderStroke(1.dp, GuardBorder),
            content = content
        )
    }
}

@Composable
private fun StatusChip(label: String, active: Boolean) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = if (active) GuardEmeraldMuted else GuardSurfaceElevated,
        border = BorderStroke(
            1.dp,
            if (active) GuardEmerald.copy(alpha = 0.45f) else GuardBorder
        )
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = if (active) GuardEmerald else GuardTextSecondary,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
        )
    }
}

@Composable
private fun AdminFeatureTimerRow(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    delayMinutes: Float,
    tagPrefix: String,
    onToggle: (Boolean) -> Unit,
    onStep: (Int) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .weight(1f)
                    .alpha(if (enabled) 1f else 0.55f)
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (enabled) GuardEmerald else GuardMuted,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyLarge,
                    color = GuardTextPrimary
                )
            }

            Switch(
                checked = enabled,
                onCheckedChange = onToggle,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("${tagPrefix}_switch"),
                colors = SwitchDefaults.colors(
                    checkedThumbColor = GuardBackground,
                    checkedTrackColor = GuardEmerald,
                    checkedBorderColor = GuardEmerald,
                    uncheckedThumbColor = GuardTextSecondary,
                    uncheckedTrackColor = GuardBackground,
                    uncheckedBorderColor = GuardBorder
                )
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .alpha(if (enabled) 1f else 0.45f),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(GuardBackground)
                    .border(1.dp, GuardBorder, RoundedCornerShape(10.dp)),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = { onStep(-1) },
                    modifier = Modifier.testTag("${tagPrefix}_dec")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Remove,
                        contentDescription = stringResource(R.string.cd_decrease_delay),
                        tint = GuardTextSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }

                Text(
                    text = "${formatDelayMinutes(delayMinutes)} min",
                    style = MaterialTheme.typography.labelLarge,
                    color = GuardTextPrimary,
                    modifier = Modifier.padding(horizontal = 8.dp)
                )

                IconButton(
                    onClick = { onStep(1) },
                    modifier = Modifier.testTag("${tagPrefix}_inc")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = stringResource(R.string.cd_increase_delay),
                        tint = GuardTextSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun TimeWindowTile(
    title: String,
    formattedTime: String,
    accent: Color,
    testTag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick,
        modifier = modifier
            .minimumInteractiveComponentSize()
            .testTag(testTag),
        shape = RoundedCornerShape(12.dp),
        color = GuardBackground,
        border = BorderStroke(1.dp, GuardBorder)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelSmall,
                color = GuardMuted
            )
            Text(
                text = formattedTime,
                style = MaterialTheme.typography.titleMedium,
                color = accent
            )
        }
    }
}

@Composable
private fun darkFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = GuardTextPrimary,
    unfocusedTextColor = GuardTextPrimary,
    focusedBorderColor = GuardEmerald,
    unfocusedBorderColor = GuardBorder,
    focusedLabelColor = GuardEmerald,
    unfocusedLabelColor = GuardTextSecondary,
    cursorColor = GuardEmerald
)

private fun formatDelayMinutes(minutes: Float): String {
    val oneDec = kotlin.math.round(minutes * 10f) / 10f
    return if (abs(minutes - oneDec) < 0.01f) {
        String.format(Locale.US, "%.1f", oneDec)
    } else {
        String.format(Locale.US, "%.2f", minutes).trimEnd('0').trimEnd('.')
    }
}
