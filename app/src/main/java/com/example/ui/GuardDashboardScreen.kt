package com.example.ui

import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AirplanemodeActive
import androidx.compose.material.icons.rounded.Alarm
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.CellTower
import androidx.compose.material.icons.rounded.CenterFocusWeak
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.WifiTethering
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.theme.GuardBackground
import com.example.ui.theme.GuardBorder
import com.example.ui.theme.GuardEmerald
import com.example.ui.theme.GuardEmeraldGlow
import com.example.ui.theme.GuardEmeraldMuted
import com.example.ui.theme.GuardMuted
import com.example.ui.theme.GuardRed
import com.example.ui.theme.GuardRedMuted
import com.example.ui.theme.GuardSurface
import com.example.ui.theme.GuardSurfaceElevated
import com.example.ui.theme.GuardTextPrimary
import com.example.ui.theme.GuardTextSecondary
import kotlin.math.abs

@Composable
fun GuardDashboardScreen(
    uiState: GuardUiState,
    onOpenAccessibilitySettings: () -> Unit,
    onRequestBatteryUnrestricted: () -> Unit,
    onOpenWriteSettings: () -> Unit,
    onOpenExactAlarmSettings: () -> Unit,
    onStepHotspot: (Int) -> Unit,
    onSetHotspot: (Float) -> Unit,
    onHotspotGuardToggleChanged: (Boolean) -> Unit,
    onStepMobileData: (Int) -> Unit,
    onSetMobileData: (Float) -> Unit,
    onMobileDataGuardToggleChanged: (Boolean) -> Unit,
    onStepAirplane: (Int) -> Unit,
    onSetAirplane: (Float) -> Unit,
    onAirplaneGuardToggleChanged: (Boolean) -> Unit,
    onCalibrateTiles: () -> Unit,
    onMasterToggleChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val focusManager = LocalFocusManager.current
    val clearFocusInteraction = remember { MutableInteractionSource() }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        if (uiState.isConnected) GuardEmerald.copy(alpha = 0.05f) else GuardBackground,
                        GuardBackground,
                        GuardBackground
                    )
                )
            )
            .clickable(
                interactionSource = clearFocusInteraction,
                indication = null
            ) {
                focusManager.clearFocus()
            },
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 560.dp)
                .padding(horizontal = 20.dp, vertical = 16.dp)
        ) {
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item {
                    TopStatusHeader(isConnected = uiState.isConnected)
                }

                item {
                    PermissionsCard(
                        accessibilityGranted = uiState.permissions.accessibilityEnabled,
                        batteryGranted = uiState.permissions.batteryUnrestricted,
                        writeSettingsGranted = uiState.permissions.writeSettingsGranted,
                        exactAlarmsGranted = uiState.permissions.exactAlarmsGranted,
                        highlightMissing = uiState.highlightMissingPermissions,
                        onAccessibilityClick = onOpenAccessibilitySettings,
                        onBatteryClick = onRequestBatteryUnrestricted,
                        onWriteSettingsClick = onOpenWriteSettings,
                        onExactAlarmsClick = onOpenExactAlarmSettings
                    )
                }

                item {
                    TimersCard(
                        hotspotDelay = uiState.hotspotDelayMinutes,
                        mobileDataDelay = uiState.mobileDataDelayMinutes,
                        airplaneDelay = uiState.airplaneDelayMinutes,
                        hotspotGuardEnabled = uiState.hotspotGuardEnabled,
                        mobileDataGuardEnabled = uiState.mobileDataGuardEnabled,
                        airplaneGuardEnabled = uiState.airplaneGuardEnabled,
                        onStepHotspot = onStepHotspot,
                        onSetHotspot = onSetHotspot,
                        onHotspotGuardToggleChanged = onHotspotGuardToggleChanged,
                        onStepMobileData = onStepMobileData,
                        onSetMobileData = onSetMobileData,
                        onMobileDataGuardToggleChanged = onMobileDataGuardToggleChanged,
                        onStepAirplane = onStepAirplane,
                        onSetAirplane = onSetAirplane,
                        onAirplaneGuardToggleChanged = onAirplaneGuardToggleChanged
                    )
                }

                item {
                    CalibrateTilesButton(
                        isCalibrated = uiState.isCalibrated,
                        isCalibrating = uiState.isCalibrating,
                        onClick = {
                            focusManager.clearFocus()
                            onCalibrateTiles()
                        }
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            MasterActivationBar(
                isActive = uiState.isMasterEnabled,
                isConnected = uiState.isConnected,
                scheduleEnabled = uiState.scheduleConfig.enabled,
                scheduleOnMinutes = uiState.scheduleConfig.onMinutesOfDay,
                onToggle = {
                    focusManager.clearFocus()
                    onMasterToggleChanged(it)
                }
            )
        }
    }
}

@Composable
private fun TopStatusHeader(isConnected: Boolean) {
    val pillBackground by animateColorAsState(
        targetValue = if (isConnected) GuardEmeraldMuted else GuardRedMuted,
        animationSpec = spring(),
        label = "statusPillBg"
    )
    val pillBorder by animateColorAsState(
        targetValue = if (isConnected) GuardEmerald.copy(alpha = 0.45f) else GuardRed.copy(alpha = 0.30f),
        animationSpec = spring(),
        label = "statusPillBorder"
    )
    val dotColor by animateColorAsState(
        targetValue = if (isConnected) GuardEmerald else GuardRed,
        animationSpec = spring(),
        label = "statusDotColor"
    )
    val textColor by animateColorAsState(
        targetValue = if (isConnected) GuardEmerald else GuardTextSecondary,
        animationSpec = spring(),
        label = "statusTextColor"
    )

    val pulseTransition = rememberInfiniteTransition(label = "connectedPulse")
    val pulseAlpha by pulseTransition.animateFloat(
        initialValue = 0.45f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulseAlpha"
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = stringResource(R.string.app_name),
            style = MaterialTheme.typography.titleLarge,
            color = GuardTextPrimary
        )

        val statusText = if (isConnected) {
            stringResource(R.string.status_connected)
        } else {
            stringResource(R.string.status_disconnected)
        }

        Surface(
            modifier = Modifier
                .testTag("status_header_pill")
                .semantics { stateDescription = statusText },
            shape = RoundedCornerShape(999.dp),
            color = pillBackground,
            border = BorderStroke(1.dp, pillBorder)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier.size(12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    if (isConnected) {
                        Box(
                            modifier = Modifier
                                .size(12.dp)
                                .alpha(pulseAlpha)
                                .clip(CircleShape)
                                .background(GuardEmeraldGlow)
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(dotColor)
                    )
                }

                Text(
                    text = statusText,
                    style = MaterialTheme.typography.labelMedium,
                    color = textColor
                )
            }
        }
    }
}

@Composable
private fun PermissionsCard(
    accessibilityGranted: Boolean,
    batteryGranted: Boolean,
    writeSettingsGranted: Boolean,
    exactAlarmsGranted: Boolean,
    highlightMissing: Boolean,
    onAccessibilityClick: () -> Unit,
    onBatteryClick: () -> Unit,
    onWriteSettingsClick: () -> Unit,
    onExactAlarmsClick: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(R.string.section_permissions),
            style = MaterialTheme.typography.labelSmall,
            color = GuardMuted,
            modifier = Modifier.padding(horizontal = 4.dp)
        )

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = GuardSurface,
            border = BorderStroke(1.dp, GuardBorder)
        ) {
            Column {
                PermissionRow(
                    icon = Icons.Rounded.AccessibilityNew,
                    label = stringResource(R.string.perm_accessibility),
                    granted = accessibilityGranted,
                    highlightError = highlightMissing && !accessibilityGranted,
                    testTag = "permission_accessibility_row",
                    onClick = onAccessibilityClick
                )
                HorizontalDivider(color = GuardBorder, thickness = 1.dp)
                PermissionRow(
                    icon = Icons.Rounded.BatteryChargingFull,
                    label = stringResource(R.string.perm_battery),
                    granted = batteryGranted,
                    highlightError = highlightMissing && !batteryGranted,
                    testTag = "permission_battery_row",
                    onClick = onBatteryClick
                )
                HorizontalDivider(color = GuardBorder, thickness = 1.dp)
                PermissionRow(
                    icon = Icons.Rounded.Tune,
                    label = stringResource(R.string.perm_write_settings),
                    granted = writeSettingsGranted,
                    highlightError = highlightMissing && !writeSettingsGranted,
                    testTag = "permission_write_settings_row",
                    onClick = onWriteSettingsClick
                )
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    HorizontalDivider(color = GuardBorder, thickness = 1.dp)
                    PermissionRow(
                        icon = Icons.Rounded.Alarm,
                        label = stringResource(R.string.perm_exact_alarm),
                        granted = exactAlarmsGranted,
                        highlightError = highlightMissing && !exactAlarmsGranted,
                        testTag = "permission_exact_alarm_row",
                        onClick = onExactAlarmsClick
                    )
                }
            }
        }
    }
}

@Composable
private fun PermissionRow(
    icon: ImageVector,
    label: String,
    granted: Boolean,
    highlightError: Boolean,
    testTag: String,
    onClick: () -> Unit
) {
    val rowHighlight by animateColorAsState(
        targetValue = if (highlightError) GuardRedMuted else Color.Transparent,
        animationSpec = tween(durationMillis = 250),
        label = "permRowHighlight"
    )
    val badgeBg by animateColorAsState(
        targetValue = if (granted) GuardEmeraldMuted else GuardSurfaceElevated,
        animationSpec = spring(),
        label = "permBadgeBg"
    )
    val iconTint by animateColorAsState(
        targetValue = if (granted) GuardEmerald else if (highlightError) GuardRed else GuardTextSecondary,
        animationSpec = spring(),
        label = "permIconTint"
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .minimumInteractiveComponentSize()
            .background(rowHighlight)
            .clickable(onClick = onClick)
            .testTag(testTag)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.weight(1f)
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(badgeBg),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(18.dp)
                )
            }

            Text(
                text = label,
                style = MaterialTheme.typography.bodyLarge,
                color = GuardTextPrimary
            )
        }

        if (granted) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(GuardEmeraldMuted),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = stringResource(R.string.cd_permission_granted),
                    tint = GuardEmerald,
                    modifier = Modifier.size(16.dp)
                )
            }
        } else {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = stringResource(R.string.cd_permission_pending),
                tint = if (highlightError) GuardRed else GuardMuted,
                modifier = Modifier.size(22.dp)
            )
        }
    }
}

@Composable
private fun TimersCard(
    hotspotDelay: Float,
    mobileDataDelay: Float,
    airplaneDelay: Float,
    hotspotGuardEnabled: Boolean,
    mobileDataGuardEnabled: Boolean,
    airplaneGuardEnabled: Boolean,
    onStepHotspot: (Int) -> Unit,
    onSetHotspot: (Float) -> Unit,
    onHotspotGuardToggleChanged: (Boolean) -> Unit,
    onStepMobileData: (Int) -> Unit,
    onSetMobileData: (Float) -> Unit,
    onMobileDataGuardToggleChanged: (Boolean) -> Unit,
    onStepAirplane: (Int) -> Unit,
    onSetAirplane: (Float) -> Unit,
    onAirplaneGuardToggleChanged: (Boolean) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(R.string.section_timers),
            style = MaterialTheme.typography.labelSmall,
            color = GuardMuted,
            modifier = Modifier.padding(horizontal = 4.dp)
        )

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = GuardSurface,
            border = BorderStroke(1.dp, GuardBorder)
        ) {
            Column {
                TimerRow(
                    icon = Icons.Rounded.WifiTethering,
                    label = stringResource(R.string.timer_hotspot),
                    delayMinutes = hotspotDelay,
                    guardEnabled = hotspotGuardEnabled,
                    testTagPrefix = "hotspot",
                    onGuardToggle = onHotspotGuardToggleChanged,
                    onStep = onStepHotspot,
                    onValueCommit = onSetHotspot
                )
                HorizontalDivider(color = GuardBorder, thickness = 1.dp)
                TimerRow(
                    icon = Icons.Rounded.CellTower,
                    label = stringResource(R.string.timer_mobile_data),
                    delayMinutes = mobileDataDelay,
                    guardEnabled = mobileDataGuardEnabled,
                    testTagPrefix = "mobile_data",
                    onGuardToggle = onMobileDataGuardToggleChanged,
                    onStep = onStepMobileData,
                    onValueCommit = onSetMobileData
                )
                HorizontalDivider(color = GuardBorder, thickness = 1.dp)
                TimerRow(
                    icon = Icons.Rounded.AirplanemodeActive,
                    label = stringResource(R.string.timer_airplane),
                    delayMinutes = airplaneDelay,
                    guardEnabled = airplaneGuardEnabled,
                    testTagPrefix = "airplane",
                    onGuardToggle = onAirplaneGuardToggleChanged,
                    onStep = onStepAirplane,
                    onValueCommit = onSetAirplane
                )
            }
        }
    }
}

@Composable
private fun TimerRow(
    icon: ImageVector,
    label: String,
    delayMinutes: Float,
    guardEnabled: Boolean,
    testTagPrefix: String,
    onGuardToggle: (Boolean) -> Unit,
    onStep: (Int) -> Unit,
    onValueCommit: (Float) -> Unit
) {
    var isFocused by remember { mutableStateOf(false) }
    var textValue by remember { mutableStateOf(formatMinutes(delayMinutes)) }

    LaunchedEffect(delayMinutes, isFocused) {
        if (!isFocused) {
            textValue = formatMinutes(delayMinutes)
        }
    }

    val focusManager = LocalFocusManager.current
    val iconTint by animateColorAsState(
        targetValue = if (guardEnabled) GuardEmerald else GuardMuted,
        animationSpec = spring(),
        label = "timerIconTint"
    )
    val iconBg by animateColorAsState(
        targetValue = if (guardEnabled) GuardEmeraldMuted else GuardSurfaceElevated,
        animationSpec = spring(),
        label = "timerIconBg"
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier
                    .weight(1f)
                    .alpha(if (guardEnabled) 1f else 0.55f)
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(iconBg),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = iconTint,
                        modifier = Modifier.size(18.dp)
                    )
                }

                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyLarge,
                    color = GuardTextPrimary
                )
            }

            Switch(
                checked = guardEnabled,
                onCheckedChange = {
                    focusManager.clearFocus()
                    onGuardToggle(it)
                },
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .semantics {
                        stateDescription = if (guardEnabled) "On" else "Off"
                    }
                    .testTag("${testTagPrefix}_guard_switch"),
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
                .alpha(if (guardEnabled) 1f else 0.45f),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(GuardBackground)
                    .border(1.dp, GuardBorder, RoundedCornerShape(12.dp)),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clickable {
                            focusManager.clearFocus()
                            onStep(-1)
                        }
                        .testTag("${testTagPrefix}_decrease_button"),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Remove,
                        contentDescription = stringResource(R.string.cd_decrease_delay),
                        tint = GuardTextSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                    modifier = Modifier.widthIn(min = 64.dp)
                ) {
                    BasicTextField(
                        value = textValue,
                        onValueChange = { raw ->
                            val sanitized = raw.filter { it.isDigit() || it == '.' }
                            if (sanitized.count { it == '.' } <= 1 && sanitized.length <= 5) {
                                textValue = sanitized
                                sanitized.toFloatOrNull()?.let { parsed ->
                                    if (parsed >= 0.1f) {
                                        onValueCommit(parsed)
                                    }
                                }
                            }
                        },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.labelLarge.copy(
                            color = GuardTextPrimary,
                            textAlign = TextAlign.End
                        ),
                        cursorBrush = SolidColor(GuardEmerald),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Decimal,
                            imeAction = ImeAction.Done
                        ),
                        keyboardActions = KeyboardActions(
                            onDone = { focusManager.clearFocus() }
                        ),
                        modifier = Modifier
                            .width(38.dp)
                            .testTag("${testTagPrefix}_delay_input")
                            .onFocusChanged { focusState ->
                                isFocused = focusState.isFocused
                                if (!focusState.isFocused) {
                                    val parsed = textValue.toFloatOrNull()
                                    if (parsed != null) {
                                        onValueCommit(parsed)
                                    }
                                    textValue = formatMinutes(delayMinutes)
                                }
                            }
                    )
                    Spacer(modifier = Modifier.width(3.dp))
                    Text(
                        text = stringResource(R.string.unit_min),
                        style = MaterialTheme.typography.labelMedium,
                        color = GuardMuted
                    )
                }

                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clickable {
                            focusManager.clearFocus()
                            onStep(1)
                        }
                        .testTag("${testTagPrefix}_increase_button"),
                    contentAlignment = Alignment.Center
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
private fun CalibrateTilesButton(
    isCalibrated: Boolean,
    isCalibrating: Boolean,
    onClick: () -> Unit
) {
    val borderColor by animateColorAsState(
        targetValue = if (isCalibrated && !isCalibrating) {
            GuardEmerald.copy(alpha = 0.45f)
        } else {
            GuardBorder
        },
        animationSpec = spring(),
        label = "calibrateBorder"
    )
    val bgColor by animateColorAsState(
        targetValue = if (isCalibrated && !isCalibrating) GuardEmeraldMuted else GuardSurface,
        animationSpec = spring(),
        label = "calibrateBg"
    )
    val contentColor by animateColorAsState(
        targetValue = if (isCalibrated && !isCalibrating) GuardEmerald else GuardTextPrimary,
        animationSpec = spring(),
        label = "calibrateContent"
    )

    val label = when {
        isCalibrating -> stringResource(R.string.calibrating_tiles)
        isCalibrated -> stringResource(R.string.calibrated_tiles)
        else -> stringResource(R.string.calibrate_tiles)
    }

    Surface(
        onClick = onClick,
        enabled = !isCalibrating,
        modifier = Modifier
            .fillMaxWidth()
            .minimumInteractiveComponentSize()
            .testTag("calibrate_tiles_button"),
        shape = RoundedCornerShape(14.dp),
        color = bgColor,
        border = BorderStroke(1.dp, borderColor)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            if (isCalibrating) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = GuardEmerald
                )
            } else {
                Icon(
                    imageVector = if (isCalibrated) Icons.Rounded.Check else Icons.Rounded.CenterFocusWeak,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(18.dp)
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.bodyLarge,
                color = contentColor
            )
        }
    }
}

@Composable
private fun MasterActivationBar(
    isActive: Boolean,
    isConnected: Boolean,
    scheduleEnabled: Boolean,
    scheduleOnMinutes: Int,
    onToggle: (Boolean) -> Unit
) {
    val borderColor by animateColorAsState(
        targetValue = if (isConnected) GuardEmerald.copy(alpha = 0.55f) else GuardBorder,
        animationSpec = spring(),
        label = "masterBorder"
    )
    val containerColor by animateColorAsState(
        targetValue = if (isConnected) GuardSurfaceElevated else GuardSurface,
        animationSpec = spring(),
        label = "masterContainer"
    )
    val shieldTint by animateColorAsState(
        targetValue = if (isConnected) GuardEmerald else GuardMuted,
        animationSpec = spring(),
        label = "masterShieldTint"
    )

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .clickable { onToggle(!isActive) }
            .testTag("master_toggle_card"),
        shape = RoundedCornerShape(18.dp),
        color = containerColor,
        border = BorderStroke(1.dp, borderColor)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (isConnected) GuardEmeraldMuted else GuardBackground),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Shield,
                        contentDescription = null,
                        tint = shieldTint,
                        modifier = Modifier.size(20.dp)
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = stringResource(R.string.master_label),
                        style = MaterialTheme.typography.titleMedium,
                        color = GuardTextPrimary
                    )
                    val subtitle = when {
                        isConnected -> stringResource(R.string.master_active)
                        scheduleEnabled && !isActive ->
                            "Off until ${com.example.receiver.ScheduleManager.formatTimeOfDay(scheduleOnMinutes)}"
                        else -> stringResource(R.string.master_inactive)
                    }
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (isConnected) GuardEmerald else GuardMuted
                    )
                }
            }

            Switch(
                checked = isActive,
                onCheckedChange = onToggle,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("master_toggle_switch"),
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
    }
}

private fun formatMinutes(minutes: Float): String {
    val oneDec = kotlin.math.round(minutes * 10f) / 10f
    return if (abs(minutes - oneDec) < 0.01f) {
        String.format(java.util.Locale.US, "%.1f", oneDec)
    } else {
        String.format(java.util.Locale.US, "%.2f", minutes).trimEnd('0').trimEnd('.')
    }
}
