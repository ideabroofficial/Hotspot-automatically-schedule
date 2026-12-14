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
import com.example.ai.GeminiVisionMapper
import com.example.ai.TileCoordinate
import com.example.ai.TileMappingResult
import com.example.data.PrefsManager
import com.example.data.TileTarget
import com.example.receiver.AutomationActions
import com.example.receiver.AutomationScheduler
import com.example.receiver.StateMonitorReceiver
import com.example.util.PermissionUtils
import com.example.util.SystemStateUtils
import java.util.concurrent.Executors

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
    }

    private val handler = Handler(Looper.getMainLooper())
    private val aiExecutor = Executors.newSingleThreadExecutor()
    private val taskQueue = ArrayDeque<TaskType>()
    private var isExecutingTask = false
    private var isCalibrating = false

    private var wakeLock: PowerManager.WakeLock? = null
    private var shouldRelockAfterBatch = false

    private var dynamicReceiver: StateMonitorReceiver? = null
    private var settingsObserver: ContentObserver? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        registerMonitors()
        AutomationScheduler.onServiceReady(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Window state/content is inspected on demand during Quick Settings automation.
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
        taskQueue.clear()
        isExecutingTask = false
        isCalibrating = false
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

        try {
            val cm = getSystemService(ConnectivityManager::class.java)
            if (cm != null) {
                val request = NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                    .build()
                val callback = object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        handler.post {
                            AutomationScheduler.evaluateMobileDataState(this@ConnectivityGuardService)
                        }
                    }

                    override fun onLost(network: Network) {
                        handler.post {
                            AutomationScheduler.evaluateMobileDataState(this@ConnectivityGuardService)
                        }
                    }
                }
                cm.registerNetworkCallback(request, callback)
                networkCallback = callback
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

        networkCallback?.let {
            try {
                getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(it)
            } catch (_: Exception) {
            }
        }
        networkCallback = null
    }

    // -------------------------------------------------------------------------
    // Calibration Flow (Single Screenshot -> Gemini Vision -> SharedPreferences)
    // -------------------------------------------------------------------------

    fun calibrateQuickSettings(onComplete: (Boolean) -> Unit) {
        handler.post {
            if (isCalibrating) {
                onComplete(false)
                return@post
            }
            isCalibrating = true
            performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)

            handler.postDelayed({
                val nodeFallback = scanAllTileBounds(page = 0)
                captureQuickSettingsBitmap { bitmap ->
                    performGlobalAction(GLOBAL_ACTION_BACK)
                    if (bitmap == null) {
                        val saved = saveMappingWithFallback(null, nodeFallback)
                        isCalibrating = false
                        onComplete(saved)
                        return@captureQuickSettingsBitmap
                    }

                    val (screenW, screenH) = getRealScreenSize()
                    aiExecutor.execute {
                        val aiResult = try {
                            GeminiVisionMapper.mapQuickSettingsTiles(
                                screenshot = bitmap,
                                screenWidth = screenW,
                                screenHeight = screenH,
                                pageIndex = 0
                            )
                        } finally {
                            bitmap.recycle()
                        }

                        val saved = saveMappingWithFallback(aiResult, nodeFallback)
                        handler.post {
                            isCalibrating = false
                            onComplete(saved)
                        }
                    }
                }
            }, CALIBRATE_OPEN_DELAY_MS)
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

    private fun captureQuickSettingsBitmap(onBitmap: (Bitmap?) -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            onBitmap(null)
            return
        }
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
                        onBitmap(null)
                    }
                }
            )
        } catch (_: Exception) {
            onBitmap(null)
        }
    }

    // -------------------------------------------------------------------------
    // AutomationActions & Lock-Screen Wake / Relock Queue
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

    private fun enqueueTask(task: TaskType) {
        handler.post {
            if (!taskQueue.contains(task)) {
                taskQueue.addLast(task)
            }
            if (!isExecutingTask) {
                prepareWakeAndStartNext()
            }
        }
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
        val km = getSystemService(KeyguardManager::class.java)
        val isScreenOff = pm?.isInteractive == false
        val isLocked = km?.isKeyguardLocked == true

        if ((isScreenOff || isLocked) && !shouldRelockAfterBatch) {
            shouldRelockAfterBatch = true
            acquireScreenWakeLock()
        }

        if (isScreenOff) {
            isExecutingTask = true
            handler.postDelayed({
                processNextTask()
            }, WAKE_SETTLE_DELAY_MS)
        } else {
            processNextTask()
        }
    }

    private fun processNextTask() {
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

        isExecutingTask = true
        runTaskAttempt(task = next, consecutiveFailures = 0)
    }

    private fun finishBatchAndRelockIfNeeded() {
        isExecutingTask = false
        performGlobalAction(GLOBAL_ACTION_BACK)
        val relock = shouldRelockAfterBatch
        shouldRelockAfterBatch = false
        if (relock) {
            handler.postDelayed({
                performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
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
    // Relentless Fast-Retry Loop + AI Auto-Heal
    // -------------------------------------------------------------------------

    private fun isTargetAchieved(task: TaskType): Boolean = when (task) {
        TaskType.RESTORE_HOTSPOT ->
            SystemStateUtils.isAirplaneModeOn(this) || SystemStateUtils.isHotspotEnabled(this)
        TaskType.RESTORE_MOBILE_DATA ->
            SystemStateUtils.isAirplaneModeOn(this) || SystemStateUtils.isMobileDataEnabled(this)
        TaskType.TURN_OFF_AIRPLANE_MODE ->
            !SystemStateUtils.isAirplaneModeOn(this)
    }

    private fun runTaskAttempt(task: TaskType, consecutiveFailures: Int) {
        if (!PrefsManager(this).isMasterEnabled() || !PermissionUtils.allPermissionsGranted(this)) {
            taskQueue.clear()
            finishBatchAndRelockIfNeeded()
            return
        }

        if (isTargetAchieved(task)) {
            onTaskCompleted(task)
            return
        }

        // Trigger AI Auto-Heal after 3 consecutive failed clicks
        if (consecutiveFailures >= AUTO_HEAL_FAILURE_THRESHOLD) {
            performAutoHealAndRetry(task)
            return
        }

        openQuickSettingsForExecution {
            if (!PrefsManager(this).isMasterEnabled() || isTargetAchieved(task)) {
                if (isTargetAchieved(task)) onTaskCompleted(task) else finishBatchAndRelockIfNeeded()
                return@openQuickSettingsForExecution
            }

            val savedCoord = PrefsManager(this).getTileCoordinate(task.toTileTarget())
            if (savedCoord != null) {
                executeCoordinateClick(task, savedCoord, consecutiveFailures)
            } else {
                // No calibrated coordinates yet: try node lookup first, else AI auto-heal
                val nodeMatch = findNodeForTask(task)
                if (nodeMatch != null) {
                    val center = centerOfNode(nodeMatch.node)
                    if (center != null) {
                        PrefsManager(this).saveTileCoordinate(task.toTileTarget(), center)
                    }
                    executeNodeOrCoordClick(task, nodeMatch, center, consecutiveFailures)
                } else {
                    performAutoHealOnOpenShade(task, page = 0)
                }
            }
        }
    }

    private fun executeCoordinateClick(
        task: TaskType,
        coord: TileCoordinate,
        consecutiveFailures: Int
    ) {
        if (coord.page > 0) {
            performPageSwipes(coord.page) {
                tapAndVerify(task, coord, consecutiveFailures)
            }
        } else {
            tapAndVerify(task, coord, consecutiveFailures)
        }
    }

    private fun tapAndVerify(
        task: TaskType,
        coord: TileCoordinate,
        consecutiveFailures: Int
    ) {
        // Critical safety re-check right before dispatching tap
        if (isTargetAchieved(task)) {
            onTaskCompleted(task)
            return
        }

        tapCoordinate(coord.x, coord.y) {
            handler.postDelayed({
                if (task == TaskType.RESTORE_MOBILE_DATA &&
                    !SystemStateUtils.isAirplaneModeOn(this) &&
                    !SystemStateUtils.isMobileDataEnabled(this)
                ) {
                    // Check if Android 12+ Internet bottom sheet opened
                    if (tryHandleInternetPanelIfOpen()) {
                        handler.postDelayed({
                            verifyAfterTap(task, consecutiveFailures)
                        }, VERIFY_AFTER_CLICK_MS)
                        return@postDelayed
                    }
                }
                verifyAfterTap(task, consecutiveFailures)
            }, VERIFY_AFTER_CLICK_MS)
        }
    }

    private fun executeNodeOrCoordClick(
        task: TaskType,
        match: MatchedTile,
        center: TileCoordinate?,
        consecutiveFailures: Int
    ) {
        if (isTargetAchieved(task)) {
            onTaskCompleted(task)
            return
        }

        val isInternetTile = task == TaskType.RESTORE_MOBILE_DATA &&
            match.matchedKeyword == "internet" &&
            !match.labelLower.contains("mobile data") &&
            !match.labelLower.contains("cellular")

        if (center != null) {
            tapCoordinate(center.x, center.y) {
                afterNodeTap(task, isInternetTile, consecutiveFailures)
            }
        } else {
            clickNodeOrParent(match.node)
            afterNodeTap(task, isInternetTile, consecutiveFailures)
        }
    }

    private fun afterNodeTap(
        task: TaskType,
        isInternetTile: Boolean,
        consecutiveFailures: Int
    ) {
        handler.postDelayed({
            if (isInternetTile && !SystemStateUtils.isMobileDataEnabled(this)) {
                if (tryHandleInternetPanelIfOpen()) {
                    handler.postDelayed({
                        verifyAfterTap(task, consecutiveFailures)
                    }, VERIFY_AFTER_CLICK_MS)
                    return@postDelayed
                }
            }
            verifyAfterTap(task, consecutiveFailures)
        }, VERIFY_AFTER_CLICK_MS)
    }

    private fun verifyAfterTap(task: TaskType, consecutiveFailures: Int) {
        if (isTargetAchieved(task)) {
            onTaskCompleted(task)
            return
        }

        // Not achieved yet -> collapse briefly if needed and retry rapidly every 1.5s
        performGlobalAction(GLOBAL_ACTION_BACK)
        handler.postDelayed({
            runTaskAttempt(task, consecutiveFailures + 1)
        }, RETRY_INTERVAL_MS)
    }

    private fun onTaskCompleted(task: TaskType) {
        if (task == TaskType.TURN_OFF_AIRPLANE_MODE && !SystemStateUtils.isAirplaneModeOn(this)) {
            // Wait ~2.5s for cellular radio initialization, then verify Mobile Data & Hotspot
            handler.postDelayed({
                if (PrefsManager(this).isMasterEnabled() && PermissionUtils.allPermissionsGranted(this)) {
                    if (!SystemStateUtils.isMobileDataEnabled(this) &&
                        !taskQueue.contains(TaskType.RESTORE_MOBILE_DATA)
                    ) {
                        taskQueue.addLast(TaskType.RESTORE_MOBILE_DATA)
                    }
                    if (!SystemStateUtils.isHotspotEnabled(this) &&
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
    // AI Auto-Heal Re-Mapping
    // -------------------------------------------------------------------------

    private fun performAutoHealAndRetry(task: TaskType) {
        openQuickSettingsForExecution {
            performAutoHealOnOpenShade(task, page = 0)
        }
    }

    private fun performAutoHealOnOpenShade(task: TaskType, page: Int) {
        val nodeFallback = scanAllTileBounds(page)
        captureQuickSettingsBitmap { bitmap ->
            if (bitmap == null) {
                val saved = saveMappingWithFallback(null, nodeFallback)
                val coord = PrefsManager(this).getTileCoordinate(task.toTileTarget())
                if (saved && coord != null) {
                    tapAndVerify(task, coord, consecutiveFailures = 0)
                } else if (page == 0 && swipeQuickSettingsNextPage()) {
                    handler.postDelayed({
                        performAutoHealOnOpenShade(task, page = 1)
                    }, 550L)
                } else {
                    performGlobalAction(GLOBAL_ACTION_BACK)
                    handler.postDelayed({
                        runTaskAttempt(task, consecutiveFailures = 0)
                    }, RETRY_INTERVAL_MS)
                }
                return@captureQuickSettingsBitmap
            }

            val (screenW, screenH) = getRealScreenSize()
            aiExecutor.execute {
                val aiResult = try {
                    GeminiVisionMapper.mapQuickSettingsTiles(
                        screenshot = bitmap,
                        screenWidth = screenW,
                        screenHeight = screenH,
                        pageIndex = page
                    )
                } finally {
                    bitmap.recycle()
                }

                saveMappingWithFallback(aiResult, nodeFallback)

                handler.post {
                    val coord = PrefsManager(this).getTileCoordinate(task.toTileTarget())
                    if (coord != null && coord.page == page) {
                        tapAndVerify(task, coord, consecutiveFailures = 0)
                    } else if (page == 0 && swipeQuickSettingsNextPage()) {
                        handler.postDelayed({
                            performAutoHealOnOpenShade(task, page = 1)
                        }, 550L)
                    } else {
                        performGlobalAction(GLOBAL_ACTION_BACK)
                        handler.postDelayed({
                            runTaskAttempt(task, consecutiveFailures = 0)
                        }, RETRY_INTERVAL_MS)
                    }
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Quick Settings Shade & Gesture Helpers
    // -------------------------------------------------------------------------

    private fun openQuickSettingsForExecution(onOpened: () -> Unit) {
        performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
        handler.postDelayed({
            if (hasSystemUiWindow()) {
                onOpened()
            } else {
                // Fallback top-edge swipe down for lock-screen / OEM shades
                swipeOpenQuickSettings()
                handler.postDelayed({
                    onOpened()
                }, 550L)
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

    private fun swipeOpenQuickSettings(): Boolean {
        val (w, h) = getRealScreenSize()
        if (w <= 0 || h <= 0) return false
        val path = Path().apply {
            moveTo(w * 0.5f, h * 0.02f)
            lineTo(w * 0.5f, h * 0.45f)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 260L))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    private fun swipeQuickSettingsNextPage(): Boolean {
        val (w, h) = getRealScreenSize()
        if (w <= 0 || h <= 0) return false
        val path = Path().apply {
            moveTo(w * 0.85f, h * 0.30f)
            lineTo(w * 0.15f, h * 0.30f)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 260L))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    private fun performPageSwipes(pages: Int, onDone: () -> Unit) {
        if (pages <= 0) {
            onDone()
            return
        }
        swipeQuickSettingsNextPage()
        handler.postDelayed({
            performPageSwipes(pages - 1, onDone)
        }, 500L)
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
        private const val CALIBRATE_OPEN_DELAY_MS = 600L
        private const val QS_OPEN_SETTLE_MS = 600L
        private const val WAKE_SETTLE_DELAY_MS = 450L
        private const val VERIFY_AFTER_CLICK_MS = 800L
        private const val RETRY_INTERVAL_MS = 1_500L
        private const val RADIO_INIT_DELAY_MS = 2_500L
        private const val RELOCK_DELAY_MS = 350L
        private const val WAKE_LOCK_TIMEOUT_MS = 35_000L
        private const val AUTO_HEAL_FAILURE_THRESHOLD = 3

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
