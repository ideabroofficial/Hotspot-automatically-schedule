package com.example.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.example.ai.AgentAction
import com.example.ai.AgentActionType
import com.example.ai.AgentGoal
import com.example.ai.GeminiVisionClient
import com.example.ai.TileCoordinate
import com.example.ai.TileMappingResult
import com.example.data.PrefsManager
import com.example.data.TileTarget
import com.example.p2p.P2PBridgeManager
import com.example.receiver.AutomationActions
import com.example.receiver.AutomationScheduler
import com.example.receiver.StateMonitorReceiver
import com.example.util.PermissionUtils
import com.example.util.SystemStateUtils
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class ConnectivityGuardService : AccessibilityService(), AutomationActions {

    private enum class TaskType {
        RESTORE_HOTSPOT,
        RESTORE_MOBILE_DATA,
        TURN_OFF_AIRPLANE_MODE;

        fun toTileTarget(): TileTarget = when (this) {
            RESTORE_HOTSPOT -> TileTarget.HOTSPOT
            RESTORE_MOBILE_DATA -> TileTarget.MOBILE_DATA
            TURN_OFF_AIRPLANE_MODE -> TileTarget.AIRPLANE_MODE
        }

        fun toAgentGoal(): AgentGoal = when (this) {
            RESTORE_HOTSPOT -> AgentGoal.ENABLE_HOTSPOT
            RESTORE_MOBILE_DATA -> AgentGoal.ENABLE_MOBILE_DATA
            TURN_OFF_AIRPLANE_MODE -> AgentGoal.DISABLE_AIRPLANE_MODE
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private val aiExecutor = Executors.newSingleThreadExecutor()
    private val taskQueue = ArrayDeque<TaskType>()
    private val pendingTasksAwaitingUnlock = mutableListOf<TaskType>()
    private val isAgentRunning = AtomicBoolean(false)

    private var isCalibrating = false
    private var wakeLock: PowerManager.WakeLock? = null
    private var shouldRelockAfterBatch = false
    private var currentTaskLockAttempts = 0
    private var currentTaskPinBlocks = 0
    private var lastScreenshotAtMs = 0L

    // Proactive QS Layout Watcher state
    private var wasInQuickSettings = false
    private var userEditedQuickSettings = false
    private var deferredWatcherSyncRunnable: Runnable? = null
    private var deferredNetworkSyncRunnable: Runnable? = null

    private var dynamicReceiver: StateMonitorReceiver? = null
    private var settingsObserver: ContentObserver? = null
    private var internetNetworkCallback: ConnectivityManager.NetworkCallback? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        registerMonitors()
        P2PBridgeManager.start(this)
        AutomationScheduler.onServiceReady(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        if (isAgentRunning.get() || isCalibrating) return

        val eventType = event.eventType
        if (eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
            eventType != AccessibilityEvent.TYPE_WINDOWS_CHANGED
        ) {
            return
        }

        val eventPkg = event.packageName?.toString()?.lowercase().orEmpty()
        val systemUiVisible = eventPkg.contains("systemui") || hasSystemUiWindow()

        if (systemUiVisible && eventPkg.contains("systemui")) {
            val eventText = buildString {
                event.text?.forEach { append(it).append(' ') }
                event.contentDescription?.let { append(it).append(' ') }
            }.lowercase()

            val inEditMode = QS_EDIT_KEYWORDS.any { eventText.contains(it) } ||
                hasQsEditModeInSystemUi()
            val inQsShade = inEditMode ||
                QS_SHADE_KEYWORDS.any { eventText.contains(it) } ||
                hasQuickSettingsTilesVisible()

            if (inQsShade) {
                wasInQuickSettings = true
                cancelDeferredWatcherSync()
            }
            if (inEditMode) {
                userEditedQuickSettings = true
                PrefsManager(this).setNeedsAiRecalibration(true)
            }
            return
        }

        // User exited Quick Settings / SystemUI
        if (wasInQuickSettings && !systemUiVisible && eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
            val edited = userEditedQuickSettings
            wasInQuickSettings = false
            userEditedQuickSettings = false

            val prefs = PrefsManager(this)
            if (edited) {
                prefs.setNeedsAiRecalibration(true)
            }

            if (prefs.needsAiRecalibration() && SystemStateUtils.hasActiveInternet(this)) {
                scheduleWatcherDeferredSync()
            }
        }
    }

    override fun onInterrupt() {
        // Silent service
    }

    override fun onUnbind(intent: Intent?): Boolean {
        cleanup()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        cleanup()
        aiExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun cleanup() {
        unregisterMonitors()
        handler.removeCallbacksAndMessages(null)
        deferredWatcherSyncRunnable = null
        deferredNetworkSyncRunnable = null
        taskQueue.clear()
        pendingTasksAwaitingUnlock.clear()
        isAgentRunning.set(false)
        isCalibrating = false
        wasInQuickSettings = false
        userEditedQuickSettings = false
        releaseWakeLock()
        if (instance === this) {
            instance = null
        }
    }

    private fun registerMonitors() {
        unregisterMonitors()

        val receiver = StateMonitorReceiver()
        val filter = IntentFilter().apply {
            addAction(SystemStateUtils.ACTION_WIFI_AP_STATE_CHANGED)
            addAction(Intent.ACTION_AIRPLANE_MODE_CHANGED)
            addAction(Intent.ACTION_USER_PRESENT)
            @Suppress("DEPRECATION")
            addAction(ConnectivityManager.CONNECTIVITY_ACTION)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(receiver, filter)
        }
        dynamicReceiver = receiver

        val observer = object : ContentObserver(handler) {
            override fun onChange(selfChange: Boolean) {
                super.onChange(selfChange)
                val airplaneOn = SystemStateUtils.isAirplaneModeOn(this@ConnectivityGuardService)
                val prefs = PrefsManager(this@ConnectivityGuardService)
                if (airplaneOn != prefs.wasAirplaneModeOn()) {
                    AutomationScheduler.onAirplaneModeChanged(this@ConnectivityGuardService, airplaneOn)
                } else {
                    AutomationScheduler.evaluateMobileDataState(this@ConnectivityGuardService)
                }
            }
        }
        try {
            contentResolver.registerContentObserver(
                Settings.Global.getUriFor("mobile_data"),
                false,
                observer
            )
            contentResolver.registerContentObserver(
                Settings.Global.getUriFor("mobile_data0"),
                false,
                observer
            )
            contentResolver.registerContentObserver(
                Settings.Global.getUriFor("mobile_data1"),
                false,
                observer
            )
            contentResolver.registerContentObserver(
                Settings.Global.getUriFor(Settings.Global.AIRPLANE_MODE_ON),
                false,
                observer
            )
            settingsObserver = observer
        } catch (_: Exception) {
        }

        // Layer 3: Persistent Internet NetworkCallback for deferred AI Vision sync & state evaluation
        try {
            val cm = getSystemService(ConnectivityManager::class.java)
            if (cm != null) {
                val request = NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build()
                val callback = object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        handler.post {
                            AutomationScheduler.evaluateMobileDataState(this@ConnectivityGuardService)
                            scheduleDeferredNetworkSyncIfNeeded()
                        }
                    }

                    override fun onLost(network: Network) {
                        handler.post {
                            AutomationScheduler.evaluateMobileDataState(this@ConnectivityGuardService)
                        }
                    }
                }
                cm.registerNetworkCallback(request, callback)
                internetNetworkCallback = callback
            }
        } catch (_: Exception) {
        }
    }

    private fun unregisterMonitors() {
        dynamicReceiver?.let {
            try {
                unregisterReceiver(it)
            } catch (_: Exception) {
            }
        }
        dynamicReceiver = null

        settingsObserver?.let {
            try {
                contentResolver.unregisterContentObserver(it)
            } catch (_: Exception) {
            }
        }
        settingsObserver = null

        internetNetworkCallback?.let {
            try {
                getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(it)
            } catch (_: Exception) {
            }
        }
        internetNetworkCallback = null
    }

    // -------------------------------------------------------------------------
    // Proactive Watcher & Layer 3 Deferred AI Vision Sync
    // -------------------------------------------------------------------------

    private fun cancelDeferredWatcherSync() {
        deferredWatcherSyncRunnable?.let { handler.removeCallbacks(it) }
        deferredWatcherSyncRunnable = null
    }

    private fun scheduleWatcherDeferredSync() {
        cancelDeferredWatcherSync()
        val runnable = Runnable {
            deferredWatcherSyncRunnable = null
            runSilentAiPixelSync()
        }
        deferredWatcherSyncRunnable = runnable
        handler.postDelayed(runnable, WATCHER_SYNC_DELAY_MS)
    }

    private fun scheduleDeferredNetworkSyncIfNeeded() {
        val prefs = PrefsManager(this)
        if (!prefs.needsAiRecalibration()) return
        if (!prefs.isMasterEnabled() || !PermissionUtils.allPermissionsGranted(this)) return

        deferredNetworkSyncRunnable?.let { handler.removeCallbacks(it) }
        val runnable = Runnable {
            deferredNetworkSyncRunnable = null
            runSilentAiPixelSync()
        }
        deferredNetworkSyncRunnable = runnable
        handler.postDelayed(runnable, NETWORK_RESTORE_SYNC_DELAY_MS)
    }

    private fun runSilentAiPixelSync() {
        val prefs = PrefsManager(this)
        if (!prefs.needsAiRecalibration()) return
        if (!prefs.isMasterEnabled() || !PermissionUtils.allPermissionsGranted(this)) return
        if (!SystemStateUtils.hasActiveInternet(this)) return
        if (!isScreenInteractiveAndUnlocked()) return
        if (isCalibrating || taskQueue.isNotEmpty() || !isAgentRunning.compareAndSet(false, true)) return

        openQuickSettingsForExecution {
            if (!isScreenInteractiveAndUnlocked()) {
                performGlobalAction(GLOBAL_ACTION_BACK)
                isAgentRunning.set(false)
                return@openQuickSettingsForExecution
            }
            val nodeFallback = scanAllTileBounds(page = 0)
            captureQuickSettingsBitmap { bitmap ->
                performGlobalAction(GLOBAL_ACTION_BACK)
                if (bitmap == null) {
                    saveMappingWithFallback(null, nodeFallback)
                    PrefsManager(this).setLastAiStatus("Screenshot unavailable (Node fallback)")
                    isAgentRunning.set(false)
                    return@captureQuickSettingsBitmap
                }

                val (screenW, screenH) = getRealScreenSize()
                aiExecutor.execute {
                    val aiResult = try {
                        GeminiVisionClient.mapQuickSettingsTiles(
                            screenshot = bitmap,
                            screenWidth = screenW,
                            screenHeight = screenH,
                            pageIndex = 0
                        )
                    } finally {
                        bitmap.recycle()
                    }

                    val prefs = PrefsManager(this)
                    prefs.setLastAiStatus(GeminiVisionClient.lastStatusMessage)
                    val saved = saveMappingWithFallback(aiResult, nodeFallback)
                    if (saved && aiResult != null && aiResult.hasAny) {
                        prefs.setNeedsAiRecalibration(false)
                    }

                    handler.post {
                        isAgentRunning.set(false)
                        if (taskQueue.isNotEmpty() && isAgentRunning.compareAndSet(false, true)) {
                            prepareWakeAndStartNext()
                        }
                    }
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Manual Calibration Flow (Button -> Gemini Vision -> SharedPreferences)
    // -------------------------------------------------------------------------

    fun calibrateQuickSettings(onComplete: (Boolean) -> Unit) {
        handler.post {
            if (isCalibrating || !isAgentRunning.compareAndSet(false, true)) {
                onComplete(false)
                return@post
            }
            isCalibrating = true
            openQuickSettingsForExecution {
                val nodeFallback = scanAllTileBounds(page = 0)
                captureQuickSettingsBitmap { bitmap ->
                    performGlobalAction(GLOBAL_ACTION_BACK)
                    if (bitmap == null) {
                        val saved = saveMappingWithFallback(null, nodeFallback)
                        PrefsManager(this).setLastAiStatus("Screenshot failed (Node fallback)")
                        isCalibrating = false
                        isAgentRunning.set(false)
                        onComplete(saved)
                        return@captureQuickSettingsBitmap
                    }

                    val (screenW, screenH) = getRealScreenSize()
                    aiExecutor.execute {
                        val aiResult = try {
                            GeminiVisionClient.mapQuickSettingsTiles(
                                screenshot = bitmap,
                                screenWidth = screenW,
                                screenHeight = screenH,
                                pageIndex = 0
                            )
                        } finally {
                            bitmap.recycle()
                        }

                        val prefs = PrefsManager(this)
                        val aiMsg = GeminiVisionClient.lastStatusMessage
                        val saved = saveMappingWithFallback(aiResult, nodeFallback)
                        if (aiResult != null && aiResult.hasAny) {
                            prefs.setLastAiStatus(aiMsg)
                            prefs.setNeedsAiRecalibration(false)
                        } else if (saved) {
                            prefs.setLastAiStatus("Node Fallback ($aiMsg)")
                        } else {
                            prefs.setLastAiStatus(aiMsg)
                        }
                        handler.post {
                            isCalibrating = false
                            isAgentRunning.set(false)
                            onComplete(saved)
                            if (taskQueue.isNotEmpty() && isAgentRunning.compareAndSet(false, true)) {
                                prepareWakeAndStartNext()
                            }
                        }
                    }
                }
            }
        }
    }

    private fun saveMappingWithFallback(
        aiResult: TileMappingResult?,
        nodeFallback: TileMappingResult
    ): Boolean {
        val merged = TileMappingResult(
            hotspot = aiResult?.hotspot ?: nodeFallback.hotspot,
            mobileData = aiResult?.mobileData ?: nodeFallback.mobileData,
            airplaneMode = aiResult?.airplaneMode ?: nodeFallback.airplaneMode
        )
        if (!merged.hasAny) return false
        PrefsManager(this).saveTileMapping(merged)
        return true
    }

    private fun captureQuickSettingsBitmap(retried: Boolean = false, onBitmap: (Bitmap?) -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            onBitmap(null)
            return
        }
        val now = android.os.SystemClock.elapsedRealtime()
        val elapsed = now - lastScreenshotAtMs
        if (elapsed in 0 until MIN_SCREENSHOT_INTERVAL_MS) {
            handler.postDelayed({
                captureQuickSettingsBitmap(retried, onBitmap)
            }, MIN_SCREENSHOT_INTERVAL_MS - elapsed)
            return
        }

        lastScreenshotAtMs = now
        try {
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                mainExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        val buffer = screenshot.hardwareBuffer
                        val colorSpace = screenshot.colorSpace
                        val bitmap = try {
                            val wrapped = Bitmap.wrapHardwareBuffer(buffer, colorSpace)
                            val software = wrapped?.copy(Bitmap.Config.ARGB_8888, false)
                            wrapped?.recycle()
                            software
                        } catch (_: Exception) {
                            null
                        } finally {
                            try {
                                buffer.close()
                            } catch (_: Exception) {
                            }
                        }
                        onBitmap(bitmap)
                    }

                    override fun onFailure(errorCode: Int) {
                        if (!retried && errorCode == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) {
                            handler.postDelayed({
                                captureQuickSettingsBitmap(retried = true, onBitmap = onBitmap)
                            }, MIN_SCREENSHOT_INTERVAL_MS)
                        } else {
                            onBitmap(null)
                        }
                    }
                }
            )
        } catch (_: Exception) {
            onBitmap(null)
        }
    }

    // -------------------------------------------------------------------------
    // AutomationActions & Lock-Screen Wake / Unlock Resume Queue
    // -------------------------------------------------------------------------

    override fun restoreHotspot() {
        enqueueTask(TaskType.RESTORE_HOTSPOT)
    }

    override fun restoreMobileData() {
        enqueueTask(TaskType.RESTORE_MOBILE_DATA)
    }

    override fun turnOffAirplaneMode() {
        enqueueTask(TaskType.TURN_OFF_AIRPLANE_MODE)
    }

    override fun onUserUnlocked() {
        handler.post {
            currentTaskLockAttempts = 0
            currentTaskPinBlocks = 0
            if (pendingTasksAwaitingUnlock.isNotEmpty()) {
                val toResume = pendingTasksAwaitingUnlock.toList()
                pendingTasksAwaitingUnlock.clear()
                for (task in toResume) {
                    if (isTaskGuardEnabled(task) && !isTargetAchieved(task) && !taskQueue.contains(task)) {
                        taskQueue.addLast(task)
                    }
                }
                if (taskQueue.isNotEmpty() && isAgentRunning.compareAndSet(false, true)) {
                    prepareWakeAndStartNext()
                }
            }
            AutomationScheduler.evaluateAllStates(this)
        }
    }

    private fun enqueueTask(task: TaskType) {
        handler.post {
            val prefs = PrefsManager(this)
            if (!prefs.isMasterEnabled() ||
                !PermissionUtils.allPermissionsGranted(this) ||
                !isTaskGuardEnabled(task)
            ) {
                return@post
            }

            if (!taskQueue.contains(task)) {
                taskQueue.addLast(task)
            }
            if (isAgentRunning.compareAndSet(false, true)) {
                prepareWakeAndStartNext()
            }
        }
    }

    private fun isTaskGuardEnabled(task: TaskType): Boolean {
        val prefs = PrefsManager(this)
        return when (task) {
            TaskType.RESTORE_HOTSPOT -> prefs.isHotspotGuardEnabled()
            TaskType.RESTORE_MOBILE_DATA -> prefs.isMobileDataGuardEnabled()
            TaskType.TURN_OFF_AIRPLANE_MODE -> prefs.isAirplaneGuardEnabled()
        }
    }

    private fun isGuardAndTaskAllowed(task: TaskType): Boolean {
        val prefs = PrefsManager(this)
        return prefs.isMasterEnabled() &&
            PermissionUtils.allPermissionsGranted(this) &&
            isTaskGuardEnabled(task)
    }

    private fun isScreenInteractiveAndUnlocked(): Boolean {
        val pm = getSystemService(PowerManager::class.java)
        val km = getSystemService(KeyguardManager::class.java)
        return pm?.isInteractive != false && km?.isDeviceLocked != true
    }

    private fun isLockScreenActive(): Boolean {
        val km = getSystemService(KeyguardManager::class.java)
        return km?.isKeyguardLocked == true || km?.isDeviceLocked == true
    }

    private fun prepareWakeAndStartNext() {
        if (taskQueue.isEmpty()) {
            finishBatchAndRelockIfNeeded()
            return
        }

        if (!PrefsManager(this).isMasterEnabled() || !PermissionUtils.allPermissionsGranted(this)) {
            taskQueue.clear()
            finishBatchAndRelockIfNeeded()
            return
        }

        val pm = getSystemService(PowerManager::class.java)
        val isScreenOff = pm?.isInteractive == false
        val isLocked = isLockScreenActive()

        if ((isScreenOff || isLocked) && !shouldRelockAfterBatch) {
            shouldRelockAfterBatch = true
        }
        if (isScreenOff || isLocked) {
            acquireScreenWakeLock()
        }

        if (isScreenOff) {
            handler.postDelayed({
                processNextTask()
            }, WAKE_SETTLE_DELAY_MS)
        } else {
            processNextTask()
        }
    }

    private fun processNextTask() {
        currentTaskLockAttempts = 0
        currentTaskPinBlocks = 0

        val next = taskQueue.removeFirstOrNull()
        if (next == null) {
            finishBatchAndRelockIfNeeded()
            return
        }

        if (!PrefsManager(this).isMasterEnabled() || !PermissionUtils.allPermissionsGranted(this)) {
            taskQueue.clear()
            finishBatchAndRelockIfNeeded()
            return
        }

        if (!isTaskGuardEnabled(next) || isTargetAchieved(next)) {
            if (isTargetAchieved(next)) {
                onTaskCompleted(next)
            } else {
                processNextTask()
            }
            return
        }

        runThreeLayerAttempt(next)
    }

    private fun pauseForUnlock(currentTask: TaskType) {
        if (isTaskGuardEnabled(currentTask) && !pendingTasksAwaitingUnlock.contains(currentTask)) {
            pendingTasksAwaitingUnlock.add(currentTask)
        }
        while (taskQueue.isNotEmpty()) {
            val queued = taskQueue.removeFirst()
            if (isTaskGuardEnabled(queued) && !pendingTasksAwaitingUnlock.contains(queued)) {
                pendingTasksAwaitingUnlock.add(queued)
            }
        }
        currentTaskLockAttempts = 0
        currentTaskPinBlocks = 0
        shouldRelockAfterBatch = false
        releaseWakeLock()
        performGlobalAction(GLOBAL_ACTION_BACK)
        isAgentRunning.set(false)
    }

    private fun finishBatchAndRelockIfNeeded() {
        performGlobalAction(GLOBAL_ACTION_BACK)
        val relock = shouldRelockAfterBatch
        shouldRelockAfterBatch = false
        isAgentRunning.set(false)
        if (relock) {
            handler.postDelayed({
                val km = getSystemService(KeyguardManager::class.java)
                if (km?.isKeyguardLocked == true) {
                    performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
                }
                releaseWakeLock()
            }, RELOCK_DELAY_MS)
        } else {
            releaseWakeLock()
        }
    }

    private fun acquireScreenWakeLock() {
        releaseWakeLock()
        try {
            val pm = getSystemService(PowerManager::class.java) ?: return
            @Suppress("DEPRECATION")
            val wl = pm.newWakeLock(
                PowerManager.FULL_WAKE_LOCK or
                    PowerManager.ACQUIRE_CAUSES_WAKEUP or
                    PowerManager.ON_AFTER_RELEASE,
                "LinkGuard:LockScreenWake"
            )
            wl.acquire(WAKE_LOCK_TIMEOUT_MS)
            wakeLock = wl
        } catch (_: Exception) {
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let { wl ->
            try {
                if (wl.isHeld) {
                    wl.release()
                }
            } catch (_: Exception) {
            }
        }
        wakeLock = null
    }

    // -------------------------------------------------------------------------
    // 3-Layer Execution Pipeline:
    //   Layer 1: Local Fast-Path (PrefsManager saved (x, y))
    //   Layer 2: Offline Accessibility Tree Fallback + needsAiRecalibration=true
    //   Layer 3 / Online Agent: Multi-step Gemini Vision Agent Loop (max 8 steps)
    // -------------------------------------------------------------------------

    private fun isTargetAchieved(task: TaskType): Boolean = when (task) {
        TaskType.RESTORE_HOTSPOT ->
            SystemStateUtils.isAirplaneModeOn(this) || SystemStateUtils.isHotspotEnabled(this)
        TaskType.RESTORE_MOBILE_DATA ->
            SystemStateUtils.isAirplaneModeOn(this) || SystemStateUtils.isMobileDataEnabled(this)
        TaskType.TURN_OFF_AIRPLANE_MODE ->
            !SystemStateUtils.isAirplaneModeOn(this)
    }

    private fun runThreeLayerAttempt(task: TaskType) {
        if (!isGuardAndTaskAllowed(task)) {
            processNextTask()
            return
        }
        if (isTargetAchieved(task)) {
            onTaskCompleted(task)
            return
        }

        val pm = getSystemService(PowerManager::class.java)
        if (isLockScreenActive()) {
            if (currentTaskLockAttempts >= MAX_LOCKSCREEN_ATTEMPTS) {
                pauseForUnlock(task)
                return
            }
            currentTaskLockAttempts++
            if (pm?.isInteractive == false) {
                acquireScreenWakeLock()
                handler.postDelayed({
                    executeThreeLayerOnAwakeScreen(task)
                }, WAKE_SETTLE_DELAY_MS)
                return
            }
        }

        executeThreeLayerOnAwakeScreen(task)
    }

    private fun executeThreeLayerOnAwakeScreen(task: TaskType) {
        if (!isGuardAndTaskAllowed(task)) {
            processNextTask()
            return
        }
        if (isTargetAchieved(task)) {
            onTaskCompleted(task)
            return
        }

        val savedCoord = PrefsManager(this).getTileCoordinate(task.toTileTarget())
        openQuickSettingsForExecution {
            if (!isGuardAndTaskAllowed(task)) {
                processNextTask()
                return@openQuickSettingsForExecution
            }
            if (isTargetAchieved(task)) {
                onTaskCompleted(task)
                return@openQuickSettingsForExecution
            }

            if (savedCoord != null) {
                executeLayer1FastPath(task, savedCoord)
            } else {
                routeAfterLayer1Miss(task)
            }
        }
    }

    private fun executeLayer1FastPath(task: TaskType, coord: TileCoordinate) {
        if (coord.page > 0) {
            performPageSwipes(coord.page) {
                tapLayer1AndVerify(task, coord)
            }
        } else {
            tapLayer1AndVerify(task, coord)
        }
    }

    private fun tapLayer1AndVerify(task: TaskType, coord: TileCoordinate) {
        if (!isGuardAndTaskAllowed(task)) {
            processNextTask()
            return
        }
        if (isTargetAchieved(task)) {
            onTaskCompleted(task)
            return
        }

        tapCoordinate(coord.x, coord.y) {
            handler.postDelayed({
                if (task == TaskType.RESTORE_MOBILE_DATA &&
                    !SystemStateUtils.isAirplaneModeOn(this) &&
                    !SystemStateUtils.isMobileDataEnabled(this) &&
                    tryHandleInternetPanelIfOpen()
                ) {
                    handler.postDelayed({
                        verifyLayer1Result(task)
                    }, VERIFY_AFTER_CLICK_MS)
                    return@postDelayed
                }
                verifyLayer1Result(task)
            }, VERIFY_AFTER_CLICK_MS)
        }
    }

    private fun verifyLayer1Result(task: TaskType) {
        if (!isGuardAndTaskAllowed(task)) {
            processNextTask()
            return
        }
        if (isTargetAchieved(task)) {
            onTaskCompleted(task)
            return
        }

        // Edge Case 3: Hotspot Wi-Fi conflict check before escalating
        if (task == TaskType.RESTORE_HOTSPOT && tryResolveHotspotWifiConflict(task)) {
            return
        }

        routeAfterLayer1Miss(task)
    }

    private fun routeAfterLayer1Miss(task: TaskType) {
        if (!isGuardAndTaskAllowed(task)) {
            processNextTask()
            return
        }
        if (isTargetAchieved(task)) {
            onTaskCompleted(task)
            return
        }

        if (!SystemStateUtils.hasActiveInternet(this)) {
            // Layer 2: Offline Accessibility Tree Fallback
            executeLayer2OfflineFallback(task, page = 0)
        } else {
            // Online: Multi-step Gemini Vision Autonomous Agent Loop
            runVisionAgentStep(task, step = 1, currentPage = 0)
        }
    }

    // -------------------------------------------------------------------------
    // Layer 2: Offline Accessibility Tree Fallback (Multi-Page QS)
    // -------------------------------------------------------------------------

    private fun executeLayer2OfflineFallback(task: TaskType, page: Int) {
        if (!isGuardAndTaskAllowed(task)) {
            processNextTask()
            return
        }
        if (isTargetAchieved(task)) {
            onTaskCompleted(task)
            return
        }

        PrefsManager(this).setNeedsAiRecalibration(true)

        val match = findNodeForTask(task)
        if (match != null) {
            val center = centerOfNode(match.node, page)
            if (center != null) {
                PrefsManager(this).saveTileCoordinate(task.toTileTarget(), center)
            }
            val isInternetTile = task == TaskType.RESTORE_MOBILE_DATA &&
                match.matchedKeyword == "internet" &&
                !match.labelLower.contains("mobile data") &&
                !match.labelLower.contains("cellular")

            val afterTap: () -> Unit = {
                handler.postDelayed({
                    if (isInternetTile && !SystemStateUtils.isMobileDataEnabled(this)) {
                        if (tryHandleInternetPanelIfOpen()) {
                            handler.postDelayed({
                                verifyLayer2Result(task)
                            }, VERIFY_AFTER_CLICK_MS)
                            return@postDelayed
                        }
                    }
                    verifyLayer2Result(task)
                }, VERIFY_AFTER_CLICK_MS)
            }

            if (center != null) {
                tapCoordinate(center.x, center.y, afterTap)
            } else {
                clickNodeOrParent(match.node)
                afterTap()
            }
            return
        }

        if (page < MAX_OFFLINE_QS_PAGES) {
            swipeQuickSettingsNextPage {
                handler.postDelayed({
                    executeLayer2OfflineFallback(task, page + 1)
                }, 550L)
            }
            return
        }

        scheduleRetry(task)
    }

    private fun verifyLayer2Result(task: TaskType) {
        if (!isGuardAndTaskAllowed(task)) {
            processNextTask()
            return
        }
        if (isTargetAchieved(task)) {
            onTaskCompleted(task)
            return
        }
        if (task == TaskType.RESTORE_HOTSPOT && tryResolveHotspotWifiConflict(task)) {
            return
        }
        scheduleRetry(task)
    }

    // -------------------------------------------------------------------------
    // Online Autonomous AI Vision Agent Loop (Max 8 Steps)
    // -------------------------------------------------------------------------

    private fun runVisionAgentStep(task: TaskType, step: Int, currentPage: Int) {
        if (!isGuardAndTaskAllowed(task)) {
            processNextTask()
            return
        }
        if (isTargetAchieved(task)) {
            onTaskCompleted(task)
            return
        }
        if (step > MAX_AGENT_STEPS) {
            scheduleRetry(task)
            return
        }

        captureQuickSettingsBitmap { bitmap ->
            if (bitmap == null) {
                executeLayer2OfflineFallback(task, page = currentPage)
                return@captureQuickSettingsBitmap
            }

            val (screenW, screenH) = getRealScreenSize()
            aiExecutor.execute {
                val action = try {
                    GeminiVisionClient.nextAgentAction(
                        screenshot = bitmap,
                        screenWidth = screenW,
                        screenHeight = screenH,
                        goal = task.toAgentGoal(),
                        manufacturer = Build.MANUFACTURER
                    )
                } finally {
                    bitmap.recycle()
                }

                PrefsManager(this).setLastAiStatus(GeminiVisionClient.lastStatusMessage)
                handler.post {
                    handleAgentAction(task, action, step, currentPage)
                }
            }
        }
    }

    private fun handleAgentAction(
        task: TaskType,
        action: AgentAction?,
        step: Int,
        currentPage: Int
    ) {
        if (!isGuardAndTaskAllowed(task)) {
            processNextTask()
            return
        }
        if (isTargetAchieved(task)) {
            onTaskCompleted(task)
            return
        }
        if (action == null) {
            executeLayer2OfflineFallback(task, page = currentPage)
            return
        }

        when (action.action) {
            AgentActionType.WAIT_FOR_UNLOCK -> {
                currentTaskPinBlocks++
                if (isLockScreenActive() &&
                    currentTaskLockAttempts < MAX_LOCKSCREEN_ATTEMPTS &&
                    currentTaskPinBlocks < MAX_LOCKSCREEN_PIN_BLOCKS
                ) {
                    scheduleRetry(task)
                } else {
                    pauseForUnlock(task)
                }
            }

            AgentActionType.DONE -> {
                if (isTargetAchieved(task)) {
                    onTaskCompleted(task)
                } else if (task == TaskType.RESTORE_HOTSPOT && tryResolveHotspotWifiConflict(task)) {
                    // Handled via Wi-Fi conflict recovery
                } else {
                    scheduleRetry(task)
                }
            }

            AgentActionType.TAP -> {
                val reasonLower = action.reason.lowercase()
                val looksLikeTargetTileTap = !reasonLower.contains("edit") &&
                    !reasonLower.contains("pencil") &&
                    !reasonLower.contains("ok") &&
                    !reasonLower.contains("confirm") &&
                    !reasonLower.contains("wifi") &&
                    !reasonLower.contains("wi-fi") &&
                    !reasonLower.contains("done")

                tapCoordinate(action.x1, action.y1) {
                    handler.postDelayed({
                        if (isTargetAchieved(task)) {
                            if (looksLikeTargetTileTap && action.x1 > 0 && action.y1 > 0) {
                                PrefsManager(this).saveTileCoordinate(
                                    task.toTileTarget(),
                                    TileCoordinate(action.x1, action.y1, currentPage)
                                )
                            }
                            onTaskCompleted(task)
                            return@postDelayed
                        }

                        if (task == TaskType.RESTORE_MOBILE_DATA &&
                            !SystemStateUtils.isAirplaneModeOn(this) &&
                            !SystemStateUtils.isMobileDataEnabled(this) &&
                            tryHandleInternetPanelIfOpen()
                        ) {
                            handler.postDelayed({
                                if (isTargetAchieved(task)) {
                                    onTaskCompleted(task)
                                } else {
                                    runVisionAgentStep(task, step + 1, currentPage)
                                }
                            }, AGENT_STEP_SETTLE_MS)
                            return@postDelayed
                        }

                        runVisionAgentStep(task, step + 1, currentPage)
                    }, AGENT_STEP_SETTLE_MS)
                }
            }

            AgentActionType.SWIPE -> {
                val isHorizontalPageSwipe =
                    kotlin.math.abs(action.x2 - action.x1) > kotlin.math.abs(action.y2 - action.y1)
                val nextPage = if (isHorizontalPageSwipe && action.x2 < action.x1) {
                    (currentPage + 1).coerceAtMost(3)
                } else if (isHorizontalPageSwipe && action.x2 > action.x1) {
                    (currentPage - 1).coerceAtLeast(0)
                } else {
                    currentPage
                }

                performSwipe(action.x1, action.y1, action.x2, action.y2, SWIPE_DURATION_MS) {
                    handler.postDelayed({
                        runVisionAgentStep(task, step + 1, nextPage)
                    }, AGENT_STEP_SETTLE_MS)
                }
            }

            AgentActionType.DRAG -> {
                PrefsManager(this).setNeedsAiRecalibration(true)
                performSwipe(action.x1, action.y1, action.x2, action.y2, DRAG_DURATION_MS) {
                    handler.postDelayed({
                        runVisionAgentStep(task, step + 1, currentPage)
                    }, AGENT_STEP_SETTLE_MS)
                }
            }
        }
    }

    // Edge Case 3: Hotspot Wi-Fi Conflict Recovery
    private fun tryResolveHotspotWifiConflict(task: TaskType): Boolean {
        if (task != TaskType.RESTORE_HOTSPOT || SystemStateUtils.isAirplaneModeOn(this)) {
            return false
        }

        // First check if a confirmation popup ("OK", "Turn on", "Turn off Wi-Fi", etc.) is on screen
        val dialogConfirm = findMatchingNode(
            preferredKeywords = HOTSPOT_CONFIRM_KEYWORDS,
            excludedKeywords = emptyList(),
            systemUiOnly = false
        )
        if (dialogConfirm != null) {
            clickNodeOrParent(dialogConfirm.node)
            handler.postDelayed({
                if (isTargetAchieved(task)) {
                    onTaskCompleted(task)
                } else {
                    scheduleRetry(task)
                }
            }, VERIFY_AFTER_CLICK_MS)
            return true
        }

        if (!SystemStateUtils.isWifiEnabled(this)) {
            return false
        }

        val wifiNode = findMatchingNode(
            preferredKeywords = WIFI_KEYWORDS,
            excludedKeywords = WIFI_EXCLUDED_KEYWORDS,
            systemUiOnly = true
        ) ?: return false

        val wifiCenter = centerOfNode(wifiNode.node)
        val afterWifiOff: () -> Unit = {
            handler.postDelayed({
                val hotspotCoord = PrefsManager(this).getTileCoordinate(TileTarget.HOTSPOT)
                val hotspotNode = findNodeForTask(TaskType.RESTORE_HOTSPOT)
                when {
                    hotspotNode != null -> {
                        val center = centerOfNode(hotspotNode.node)
                        if (center != null) {
                            tapCoordinate(center.x, center.y) {
                                handler.postDelayed({
                                    if (isTargetAchieved(task)) onTaskCompleted(task) else scheduleRetry(task)
                                }, VERIFY_AFTER_CLICK_MS)
                            }
                        } else {
                            clickNodeOrParent(hotspotNode.node)
                            handler.postDelayed({
                                if (isTargetAchieved(task)) onTaskCompleted(task) else scheduleRetry(task)
                            }, VERIFY_AFTER_CLICK_MS)
                        }
                    }
                    hotspotCoord != null -> {
                        tapCoordinate(hotspotCoord.x, hotspotCoord.y) {
                            handler.postDelayed({
                                if (isTargetAchieved(task)) onTaskCompleted(task) else scheduleRetry(task)
                            }, VERIFY_AFTER_CLICK_MS)
                        }
                    }
                    else -> scheduleRetry(task)
                }
            }, WIFI_OFF_SETTLE_MS)
        }

        if (wifiCenter != null) {
            tapCoordinate(wifiCenter.x, wifiCenter.y, afterWifiOff)
        } else {
            clickNodeOrParent(wifiNode.node)
            afterWifiOff()
        }
        return true
    }

    private fun scheduleRetry(task: TaskType) {
        performGlobalAction(GLOBAL_ACTION_BACK)

        if (isLockScreenActive() && currentTaskLockAttempts >= MAX_LOCKSCREEN_ATTEMPTS) {
            pauseForUnlock(task)
            return
        }

        handler.postDelayed({
            if (!isGuardAndTaskAllowed(task)) {
                processNextTask()
                return@postDelayed
            }
            if (isTargetAchieved(task)) {
                onTaskCompleted(task)
                return@postDelayed
            }
            if (isLockScreenActive() && currentTaskLockAttempts >= MAX_LOCKSCREEN_ATTEMPTS) {
                pauseForUnlock(task)
                return@postDelayed
            }
            runThreeLayerAttempt(task)
        }, RETRY_INTERVAL_MS)
    }

    private fun onTaskCompleted(task: TaskType) {
        currentTaskLockAttempts = 0
        currentTaskPinBlocks = 0
        if (task == TaskType.TURN_OFF_AIRPLANE_MODE && !SystemStateUtils.isAirplaneModeOn(this)) {
            // Wait ~2.5s for cellular radio init, then restore only enabled guards
            handler.postDelayed({
                val prefs = PrefsManager(this)
                if (prefs.isMasterEnabled() && PermissionUtils.allPermissionsGranted(this)) {
                    if (prefs.isMobileDataGuardEnabled() &&
                        !SystemStateUtils.isMobileDataEnabled(this) &&
                        !taskQueue.contains(TaskType.RESTORE_MOBILE_DATA)
                    ) {
                        taskQueue.addLast(TaskType.RESTORE_MOBILE_DATA)
                    }
                    if (prefs.isHotspotGuardEnabled() &&
                        !SystemStateUtils.isHotspotEnabled(this) &&
                        !taskQueue.contains(TaskType.RESTORE_HOTSPOT)
                    ) {
                        taskQueue.addLast(TaskType.RESTORE_HOTSPOT)
                    }
                }
                processNextTask()
            }, RADIO_INIT_DELAY_MS)
            return
        }

        handler.postDelayed({
            processNextTask()
        }, 250L)
    }

    // -------------------------------------------------------------------------
    // Quick Settings Shade & Gesture Helpers
    // -------------------------------------------------------------------------

    private fun openQuickSettingsForExecution(onOpened: () -> Unit) {
        performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
        handler.postDelayed({
            if (hasQuickSettingsTilesVisible()) {
                onOpened()
            } else {
                // On lock screens, SystemUI window is already present, so verify QS tiles explicitly
                // and swipe down from status bar when GLOBAL_ACTION_QUICK_SETTINGS didn't pull down shade.
                swipeOpenQuickSettings {
                    handler.postDelayed({
                        onOpened()
                    }, 550L)
                }
            }
        }, QS_OPEN_SETTLE_MS)
    }

    private fun hasSystemUiWindow(): Boolean {
        val activeWindows = try {
            windows
        } catch (_: Exception) {
            null
        }
        if (!activeWindows.isNullOrEmpty()) {
            for (window in activeWindows) {
                val pkg = window.root?.packageName?.toString()?.lowercase().orEmpty()
                if (pkg.contains("systemui")) {
                    return true
                }
            }
        }
        val activePkg = rootInActiveWindow?.packageName?.toString()?.lowercase().orEmpty()
        return activePkg.contains("systemui")
    }

    private fun hasQsEditModeInSystemUi(): Boolean {
        val roots = collectCandidateRoots(systemUiOnly = true)
        for (root in roots) {
            if (containsAnyKeyword(root, QS_EDIT_KEYWORDS, maxDepth = 5)) {
                return true
            }
        }
        return false
    }

    private fun hasQuickSettingsTilesVisible(): Boolean {
        val roots = collectCandidateRoots(systemUiOnly = true)
        for (root in roots) {
            if (containsAnyKeyword(root, QS_SHADE_KEYWORDS, maxDepth = 5)) {
                return true
            }
        }
        return false
    }

    private fun containsAnyKeyword(
        node: AccessibilityNodeInfo?,
        keywords: List<String>,
        maxDepth: Int,
        depth: Int = 0
    ): Boolean {
        if (node == null || depth > maxDepth) return false
        val text = node.text?.toString()?.lowercase().orEmpty()
        val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
        val combined = "$text $desc"
        if (keywords.any { combined.contains(it) }) return true

        val count = node.childCount.coerceAtMost(18)
        for (i in 0 until count) {
            if (containsAnyKeyword(node.getChild(i), keywords, maxDepth, depth + 1)) {
                return true
            }
        }
        return false
    }

    private fun tapCoordinate(x: Int, y: Int, onDone: () -> Unit) {
        val (w, h) = getRealScreenSize()
        val safeX = x.coerceIn(1, (w - 1).coerceAtLeast(1)).toFloat()
        val safeY = y.coerceIn(1, (h - 1).coerceAtLeast(1)).toFloat()

        val path = Path().apply {
            moveTo(safeX, safeY)
            lineTo(safeX, safeY)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 60L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()

        val dispatched = dispatchGesture(
            gesture,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    onDone()
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    onDone()
                }
            },
            handler
        )

        if (!dispatched) {
            onDone()
        }
    }

    private fun performSwipe(
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        durationMs: Long,
        onDone: () -> Unit
    ) {
        val (w, h) = getRealScreenSize()
        val maxX = (w - 1).coerceAtLeast(1)
        val maxY = (h - 1).coerceAtLeast(1)

        val sx = x1.coerceIn(1, maxX).toFloat()
        val sy = y1.coerceIn(1, maxY).toFloat()
        val ex = x2.coerceIn(1, maxX).toFloat()
        val ey = y2.coerceIn(1, maxY).toFloat()

        val path = Path().apply {
            moveTo(sx, sy)
            lineTo(ex, ey)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceAtLeast(120L))
        val gesture = GestureDescription.Builder().addStroke(stroke).build()

        val dispatched = dispatchGesture(
            gesture,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    onDone()
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    onDone()
                }
            },
            handler
        )

        if (!dispatched) {
            onDone()
        }
    }

    private fun swipeOpenQuickSettings(onDone: () -> Unit) {
        val (w, h) = getRealScreenSize()
        if (w <= 0 || h <= 0) {
            onDone()
            return
        }
        performSwipe((w * 0.5f).toInt(), (h * 0.02f).toInt(), (w * 0.5f).toInt(), (h * 0.45f).toInt(), 260L, onDone)
    }

    private fun swipeQuickSettingsNextPage(onDone: () -> Unit) {
        val (w, h) = getRealScreenSize()
        if (w <= 0 || h <= 0) {
            onDone()
            return
        }
        performSwipe((w * 0.85f).toInt(), (h * 0.30f).toInt(), (w * 0.15f).toInt(), (h * 0.30f).toInt(), 260L, onDone)
    }

    private fun performPageSwipes(pages: Int, onDone: () -> Unit) {
        if (pages <= 0) {
            onDone()
            return
        }
        swipeQuickSettingsNextPage {
            handler.postDelayed({
                performPageSwipes(pages - 1, onDone)
            }, 350L)
        }
    }

    private fun getRealScreenSize(): Pair<Int, Int> {
        val wm = getSystemService(WindowManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && wm != null) {
            val bounds = wm.currentWindowMetrics.bounds
            if (bounds.width() > 0 && bounds.height() > 0) {
                return bounds.width() to bounds.height()
            }
        }
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm?.defaultDisplay?.getRealMetrics(metrics)
        return if (metrics.widthPixels > 0 && metrics.heightPixels > 0) {
            metrics.widthPixels to metrics.heightPixels
        } else {
            val resMetrics = resources.displayMetrics
            resMetrics.widthPixels.coerceAtLeast(1080) to resMetrics.heightPixels.coerceAtLeast(1920)
        }
    }

    // -------------------------------------------------------------------------
    // Accessibility Node Fallback & Android 12+ Internet Panel Handler
    // -------------------------------------------------------------------------

    private data class MatchedTile(
        val node: AccessibilityNodeInfo,
        val labelLower: String,
        val matchedKeyword: String
    )

    private fun scanAllTileBounds(page: Int): TileMappingResult {
        val hotspot = findMatchingNode(HOTSPOT_KEYWORDS, HOTSPOT_EXCLUDED_KEYWORDS, systemUiOnly = true)
            ?.let { centerOfNode(it.node, page) }
        val data = findMatchingNode(MOBILE_DATA_KEYWORDS, MOBILE_DATA_EXCLUDED_KEYWORDS, systemUiOnly = true)
            ?.let { centerOfNode(it.node, page) }
        val airplane = findMatchingNode(AIRPLANE_KEYWORDS, AIRPLANE_EXCLUDED_KEYWORDS, systemUiOnly = true)
            ?.let { centerOfNode(it.node, page) }
        return TileMappingResult(hotspot = hotspot, mobileData = data, airplaneMode = airplane)
    }

    private fun centerOfNode(node: AccessibilityNodeInfo, page: Int = 0): TileCoordinate? {
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (rect.width() <= 0 || rect.height() <= 0) return null
        return TileCoordinate(x = rect.centerX(), y = rect.centerY(), page = page)
    }

    private fun findNodeForTask(task: TaskType): MatchedTile? {
        val (keywords, excluded) = when (task) {
            TaskType.RESTORE_HOTSPOT -> HOTSPOT_KEYWORDS to HOTSPOT_EXCLUDED_KEYWORDS
            TaskType.RESTORE_MOBILE_DATA -> MOBILE_DATA_KEYWORDS to MOBILE_DATA_EXCLUDED_KEYWORDS
            TaskType.TURN_OFF_AIRPLANE_MODE -> AIRPLANE_KEYWORDS to AIRPLANE_EXCLUDED_KEYWORDS
        }
        return findMatchingNode(keywords, excluded, systemUiOnly = true)
            ?: findMatchingNode(keywords, excluded, systemUiOnly = false)
    }

    private fun tryHandleInternetPanelIfOpen(): Boolean {
        val dataToggle = findMatchingNode(
            preferredKeywords = listOf("mobile data", "cellular data", "5g", "4g", "lte"),
            excludedKeywords = MOBILE_DATA_EXCLUDED_KEYWORDS,
            systemUiOnly = false
        ) ?: return false

        clickNodeOrParent(dataToggle.node)
        handler.postDelayed({
            val doneButton = findMatchingNode(
                preferredKeywords = listOf("done"),
                excludedKeywords = emptyList(),
                systemUiOnly = false
            )
            if (doneButton != null) {
                clickNodeOrParent(doneButton.node)
            }
        }, 350L)
        return true
    }

    private fun findMatchingNode(
        preferredKeywords: List<String>,
        excludedKeywords: List<String>,
        systemUiOnly: Boolean
    ): MatchedTile? {
        val roots = collectCandidateRoots(systemUiOnly)
        for (keyword in preferredKeywords) {
            for (root in roots) {
                val match = searchSubtree(root, keyword, excludedKeywords)
                if (match != null) return match
            }
        }
        return null
    }

    private fun collectCandidateRoots(systemUiOnly: Boolean): List<AccessibilityNodeInfo> {
        val roots = mutableListOf<AccessibilityNodeInfo>()
        val activeWindows = try {
            windows
        } catch (_: Exception) {
            null
        }

        if (!activeWindows.isNullOrEmpty()) {
            for (window in activeWindows) {
                val root = window.root ?: continue
                val pkg = root.packageName?.toString()?.lowercase().orEmpty()
                val isSystemWindow = window.type == AccessibilityWindowInfo.TYPE_SYSTEM ||
                    pkg.contains("systemui")
                if (!systemUiOnly || isSystemWindow) {
                    roots.add(root)
                }
            }
        }

        if (!systemUiOnly || roots.isEmpty()) {
            rootInActiveWindow?.let { activeRoot ->
                if (roots.none { it == activeRoot }) {
                    roots.add(activeRoot)
                }
            }
        }

        return roots
    }

    private fun searchSubtree(
        node: AccessibilityNodeInfo?,
        keyword: String,
        excludedKeywords: List<String>
    ): MatchedTile? {
        if (node == null) return null

        val textLower = node.text?.toString()?.trim()?.lowercase().orEmpty()
        val descLower = node.contentDescription?.toString()?.trim()?.lowercase().orEmpty()
        val combined = "$textLower $descLower".trim()

        if (combined.isNotEmpty() && !excludedKeywords.any { combined.contains(it) }) {
            val matches = if (keyword == "data") {
                combined == "data" || Regex("\\bdata\\b").containsMatchIn(combined)
            } else {
                combined.contains(keyword)
            }
            if (matches) {
                return MatchedTile(node, combined, keyword)
            }
        }

        for (i in 0 until node.childCount) {
            val childMatch = searchSubtree(node.getChild(i), keyword, excludedKeywords)
            if (childMatch != null) return childMatch
        }
        return null
    }

    private fun clickNodeOrParent(node: AccessibilityNodeInfo): Boolean {
        var current: AccessibilityNodeInfo? = node
        var depth = 0
        while (current != null && depth < MAX_PARENT_TRAVERSAL) {
            if (current.isClickable && current.isEnabled) {
                return current.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            current = current.parent
            depth++
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    companion object {
        @Volatile
        var instance: ConnectivityGuardService? = null
            private set

        private const val MAX_PARENT_TRAVERSAL = 6
        private const val MAX_AGENT_STEPS = 8
        private const val MAX_OFFLINE_QS_PAGES = 2
        const val MAX_LOCKSCREEN_ATTEMPTS = 3
        private const val MAX_LOCKSCREEN_PIN_BLOCKS = 2
        private const val CALIBRATE_OPEN_DELAY_MS = 750L
        private const val QS_OPEN_SETTLE_MS = 750L
        private const val WAKE_SETTLE_DELAY_MS = 600L
        private const val VERIFY_AFTER_CLICK_MS = 850L
        private const val AGENT_STEP_SETTLE_MS = 900L
        private const val MIN_SCREENSHOT_INTERVAL_MS = 1_150L
        private const val SWIPE_DURATION_MS = 280L
        private const val DRAG_DURATION_MS = 600L
        private const val WIFI_OFF_SETTLE_MS = 600L
        private const val RETRY_INTERVAL_MS = 1_500L
        private const val RADIO_INIT_DELAY_MS = 2_500L
        private const val WATCHER_SYNC_DELAY_MS = 2_500L
        private const val NETWORK_RESTORE_SYNC_DELAY_MS = 2_000L
        private const val RELOCK_DELAY_MS = 350L
        private const val WAKE_LOCK_TIMEOUT_MS = 45_000L

        private val QS_EDIT_KEYWORDS = listOf(
            "edit",
            "rearrange",
            "hold and drag",
            "drag to add",
            "available tiles",
            "pencil"
        )

        private val QS_SHADE_KEYWORDS = listOf(
            "quick settings",
            "hotspot",
            "mobile data",
            "internet",
            "airplane",
            "wi-fi",
            "bluetooth",
            "flashlight"
        )

        private val HOTSPOT_KEYWORDS = listOf(
            "personal hotspot",
            "mobile hotspot",
            "wi-fi hotspot",
            "wifi hotspot",
            "portable hotspot",
            "hotspot",
            "tethering"
        )
        private val HOTSPOT_EXCLUDED_KEYWORDS = listOf(
            "usb tethering",
            "bluetooth tethering",
            "ethernet tethering"
        )
        private val HOTSPOT_CONFIRM_KEYWORDS = listOf(
            "turn on",
            "turn off wi-fi",
            "continue",
            "ok"
        )

        private val WIFI_KEYWORDS = listOf(
            "wi-fi",
            "wifi",
            "wlan"
        )
        private val WIFI_EXCLUDED_KEYWORDS = listOf(
            "hotspot",
            "tethering",
            "calling",
            "scan"
        )

        private val MOBILE_DATA_KEYWORDS = listOf(
            "mobile data",
            "cellular data",
            "cellular",
            "internet",
            "data"
        )
        private val MOBILE_DATA_EXCLUDED_KEYWORDS = listOf(
            "data saver",
            "saver",
            "data usage",
            "usage",
            "roaming",
            "battery"
        )

        private val AIRPLANE_KEYWORDS = listOf(
            "airplane mode",
            "flight mode",
            "aeroplane mode",
            "airplane",
            "flight"
        )
        private val AIRPLANE_EXCLUDED_KEYWORDS = listOf(
            "bluetooth",
            "wi-fi"
        )
    }
}
