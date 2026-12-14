package com.example.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.graphics.Path
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.example.data.PrefsManager
import com.example.receiver.AutomationActions
import com.example.receiver.AutomationScheduler
import com.example.receiver.StateMonitorReceiver
import com.example.util.PermissionUtils
import com.example.util.SystemStateUtils

class ConnectivityGuardService : AccessibilityService(), AutomationActions {

    private enum class TaskType {
        RESTORE_HOTSPOT,
        RESTORE_MOBILE_DATA,
        TURN_OFF_AIRPLANE_MODE
    }

    private val handler = Handler(Looper.getMainLooper())
    private val taskQueue = ArrayDeque<TaskType>()
    private var isExecutingTask = false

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
        super.onDestroy()
    }

    private fun cleanup() {
        unregisterMonitors()
        handler.removeCallbacksAndMessages(null)
        taskQueue.clear()
        isExecutingTask = false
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
            // Best-effort observer registration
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
            // Best-effort callback registration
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
                processNextTask()
            }
        }
    }

    private fun processNextTask() {
        val next = taskQueue.removeFirstOrNull()
        if (next == null) {
            isExecutingTask = false
            return
        }

        if (!PrefsManager(this).isMasterEnabled() || !PermissionUtils.allPermissionsGranted(this)) {
            taskQueue.clear()
            isExecutingTask = false
            return
        }

        isExecutingTask = true
        when (next) {
            TaskType.RESTORE_HOTSPOT -> executeRestoreHotspot()
            TaskType.RESTORE_MOBILE_DATA -> executeRestoreMobileData()
            TaskType.TURN_OFF_AIRPLANE_MODE -> executeTurnOffAirplaneMode()
        }
    }

    private fun finishTask(collapseShade: Boolean = true, delayBeforeNextMs: Long = 450L) {
        if (collapseShade) {
            performGlobalAction(GLOBAL_ACTION_BACK)
        }
        handler.postDelayed({
            isExecutingTask = false
            processNextTask()
        }, delayBeforeNextMs)
    }

    private fun executeRestoreHotspot() {
        if (SystemStateUtils.isAirplaneModeOn(this) || SystemStateUtils.isHotspotEnabled(this)) {
            finishTask(collapseShade = false, delayBeforeNextMs = 100L)
            return
        }

        openQuickSettingsAndFindTile(
            preferredKeywords = HOTSPOT_KEYWORDS,
            excludedKeywords = HOTSPOT_EXCLUDED_KEYWORDS
        ) { match ->
            if (match != null &&
                !SystemStateUtils.isAirplaneModeOn(this) &&
                !SystemStateUtils.isHotspotEnabled(this)
            ) {
                clickNodeOrParent(match.node)
                handler.postDelayed({ finishTask(collapseShade = true) }, 450L)
            } else {
                finishTask(collapseShade = match != null)
            }
        }
    }

    private fun executeRestoreMobileData() {
        if (SystemStateUtils.isAirplaneModeOn(this) || SystemStateUtils.isMobileDataEnabled(this)) {
            finishTask(collapseShade = false, delayBeforeNextMs = 100L)
            return
        }

        openQuickSettingsAndFindTile(
            preferredKeywords = MOBILE_DATA_KEYWORDS,
            excludedKeywords = MOBILE_DATA_EXCLUDED_KEYWORDS
        ) { match ->
            if (match == null ||
                SystemStateUtils.isAirplaneModeOn(this) ||
                SystemStateUtils.isMobileDataEnabled(this)
            ) {
                finishTask(collapseShade = true)
                return@openQuickSettingsAndFindTile
            }

            val isInternetTile = match.matchedKeyword == "internet" &&
                !match.labelLower.contains("mobile data") &&
                !match.labelLower.contains("cellular")

            clickNodeOrParent(match.node)

            if (isInternetTile) {
                // Handle Android 12+ SystemUI Internet bottom sheet
                handler.postDelayed({
                    handleInternetPanelToggle()
                }, 750L)
            } else {
                handler.postDelayed({ finishTask(collapseShade = true) }, 450L)
            }
        }
    }

    private fun handleInternetPanelToggle() {
        if (!SystemStateUtils.isAirplaneModeOn(this) && !SystemStateUtils.isMobileDataEnabled(this)) {
            val dataToggle = findMatchingNode(
                preferredKeywords = listOf("mobile data", "cellular data", "5g", "4g", "lte"),
                excludedKeywords = MOBILE_DATA_EXCLUDED_KEYWORDS,
                systemUiOnly = false
            )
            if (dataToggle != null) {
                clickNodeOrParent(dataToggle.node)
            }
        }

        handler.postDelayed({
            val doneButton = findMatchingNode(
                preferredKeywords = listOf("done"),
                excludedKeywords = emptyList(),
                systemUiOnly = false
            )
            if (doneButton != null) {
                clickNodeOrParent(doneButton.node)
                handler.postDelayed({ finishTask(collapseShade = true) }, 350L)
            } else {
                performGlobalAction(GLOBAL_ACTION_BACK)
                handler.postDelayed({ finishTask(collapseShade = true) }, 350L)
            }
        }, 400L)
    }

    private fun executeTurnOffAirplaneMode() {
        // STRICT SAFETY GUARD: NEVER click Airplane Mode tile unless Airplane Mode is currently ON
        if (!SystemStateUtils.isAirplaneModeOn(this)) {
            finishTask(collapseShade = false, delayBeforeNextMs = 100L)
            return
        }

        openQuickSettingsAndFindTile(
            preferredKeywords = AIRPLANE_KEYWORDS,
            excludedKeywords = AIRPLANE_EXCLUDED_KEYWORDS
        ) { match ->
            if (match != null && SystemStateUtils.isAirplaneModeOn(this)) {
                clickNodeOrParent(match.node)
                // Wait ~2.6s for cellular radio initialization, then restore Mobile Data & Hotspot if OFF
                handler.postDelayed({
                    if (!SystemStateUtils.isAirplaneModeOn(this) &&
                        PrefsManager(this).isMasterEnabled() &&
                        PermissionUtils.allPermissionsGranted(this)
                    ) {
                        val needsData = !SystemStateUtils.isMobileDataEnabled(this)
                        val needsHotspot = !SystemStateUtils.isHotspotEnabled(this)

                        if (needsData && !taskQueue.contains(TaskType.RESTORE_MOBILE_DATA)) {
                            taskQueue.addLast(TaskType.RESTORE_MOBILE_DATA)
                        }
                        if (needsHotspot && !taskQueue.contains(TaskType.RESTORE_HOTSPOT)) {
                            taskQueue.addLast(TaskType.RESTORE_HOTSPOT)
                        }
                        if (needsData || needsHotspot) {
                            finishTask(collapseShade = false, delayBeforeNextMs = 200L)
                            return@postDelayed
                        }
                    }
                    finishTask(collapseShade = true)
                }, RADIO_INIT_DELAY_MS)
            } else {
                finishTask(collapseShade = true)
            }
        }
    }

    private data class MatchedTile(
        val node: AccessibilityNodeInfo,
        val labelLower: String,
        val matchedKeyword: String
    )

    private fun openQuickSettingsAndFindTile(
        preferredKeywords: List<String>,
        excludedKeywords: List<String>,
        onResult: (MatchedTile?) -> Unit
    ) {
        performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
        searchTileWithRetries(
            preferredKeywords = preferredKeywords,
            excludedKeywords = excludedKeywords,
            attemptsRemaining = 3,
            triedSwipe = false,
            initialDelayMs = 750L,
            onResult = onResult
        )
    }

    private fun searchTileWithRetries(
        preferredKeywords: List<String>,
        excludedKeywords: List<String>,
        attemptsRemaining: Int,
        triedSwipe: Boolean,
        initialDelayMs: Long,
        onResult: (MatchedTile?) -> Unit
    ) {
        handler.postDelayed({
            val found = findMatchingNode(preferredKeywords, excludedKeywords, systemUiOnly = true)
                ?: findMatchingNode(preferredKeywords, excludedKeywords, systemUiOnly = false)

            if (found != null) {
                onResult(found)
                return@postDelayed
            }

            if (attemptsRemaining > 0) {
                searchTileWithRetries(
                    preferredKeywords = preferredKeywords,
                    excludedKeywords = excludedKeywords,
                    attemptsRemaining = attemptsRemaining - 1,
                    triedSwipe = triedSwipe,
                    initialDelayMs = 350L,
                    onResult = onResult
                )
            } else if (!triedSwipe && swipeQuickSettingsNextPage()) {
                searchTileWithRetries(
                    preferredKeywords = preferredKeywords,
                    excludedKeywords = excludedKeywords,
                    attemptsRemaining = 2,
                    triedSwipe = true,
                    initialDelayMs = 550L,
                    onResult = onResult
                )
            } else {
                onResult(null)
            }
        }, initialDelayMs)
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
                if (match != null) {
                    return match
                }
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

    private fun swipeQuickSettingsNextPage(): Boolean {
        val metrics = resources.displayMetrics
        val width = metrics.widthPixels.toFloat()
        val height = metrics.heightPixels.toFloat()
        if (width <= 0f || height <= 0f) return false

        val path = Path().apply {
            moveTo(width * 0.85f, height * 0.30f)
            lineTo(width * 0.15f, height * 0.30f)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 260L))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    companion object {
        @Volatile
        var instance: ConnectivityGuardService? = null
            private set

        private const val MAX_PARENT_TRAVERSAL = 6
        private const val RADIO_INIT_DELAY_MS = 2_600L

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
