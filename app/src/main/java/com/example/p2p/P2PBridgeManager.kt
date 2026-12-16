package com.example.p2p

import android.content.Context
import android.net.ConnectivityManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import androidx.annotation.VisibleForTesting
import com.example.data.PrefsManager
import com.example.data.ScheduleConfig
import com.example.data.ScheduleOverrideMode
import com.example.data.TileTarget
import com.example.receiver.AutomationScheduler
import com.example.receiver.ScheduleManager
import com.example.service.ConnectivityGuardService
import com.example.util.PermissionUtils
import com.example.util.SystemStateUtils
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.InputStreamReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

enum class PeerTransport {
    LOCAL,
    LAN,
    RELAY
}

data class PeerDeviceState(
    val deviceId: String,
    val deviceName: String,
    val transport: PeerTransport,
    val ipAddress: String = "",
    val port: Int = 0,
    val lastSeenMs: Long = System.currentTimeMillis(),
    val masterEnabled: Boolean = false,
    val hotspotGuardEnabled: Boolean = true,
    val mobileDataGuardEnabled: Boolean = true,
    val airplaneGuardEnabled: Boolean = true,
    val hotspotDelayMinutes: Float = PrefsManager.DEFAULT_HOTSPOT_DELAY_MIN,
    val mobileDataDelayMinutes: Float = PrefsManager.DEFAULT_MOBILE_DATA_DELAY_MIN,
    val airplaneDelayMinutes: Float = PrefsManager.DEFAULT_AIRPLANE_DELAY_MIN,
    val scheduleEnabled: Boolean = false,
    val scheduleOffMinutes: Int = 0,
    val scheduleOnMinutes: Int = 360,
    val scheduleOverride: ScheduleOverrideMode = ScheduleOverrideMode.NONE,
    val permissionsAllGranted: Boolean = false,
    val isCalibrated: Boolean = false,
    val lastAiStatus: String = "Ready",
    val isHotspotOn: Boolean = false,
    val isMobileDataOn: Boolean = false,
    val isAirplaneOn: Boolean = false
)

object P2PBridgeManager {

    private const val DEFAULT_TCP_PORT = 47832
    private const val UDP_DISCOVERY_PORT = 47833
    private const val NSD_SERVICE_TYPE = "_linkguard._tcp."
    private const val NTFY_BASE_URL = "https://ntfy.sh"
    private const val PEER_STALE_MS = 180_000L

    private val started = AtomicBoolean(false)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExecutor = Executors.newCachedThreadPool()

    private val discoveredPeers = ConcurrentHashMap<String, PeerDeviceState>()
    private val pendingRelayAcks = ConcurrentHashMap<String, AckWaiter>()

    private val _peers = MutableStateFlow<List<PeerDeviceState>>(emptyList())
    val peers: StateFlow<List<PeerDeviceState>> = _peers.asStateFlow()

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var udpSocket: DatagramSocket? = null

    @Volatile
    private var boundPort: Int = DEFAULT_TCP_PORT

    @Volatile
    private var nsdManager: NsdManager? = null
    private var registrationListener: NsdManager.RegistrationListener? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null

    @Volatile
    private var relayConn: HttpURLConnection? = null

    private var beaconRunnable: Runnable? = null

    private data class AckWaiter(
        val latch: CountDownLatch = CountDownLatch(1),
        @Volatile var result: PeerDeviceState? = null
    )

    fun start(context: Context) {
        appContext = context.applicationContext
        if (!started.compareAndSet(false, true)) {
            refreshPeers()
            return
        }

        ioExecutor.execute { startTcpServer() }
        ioExecutor.execute { startUdpDiscoveryListener() }
        ioExecutor.execute { startNsdService() }
        ioExecutor.execute { startRelayLoop() }
        schedulePeriodicBeacon()
    }

    fun stop() {
        if (!started.compareAndSet(true, false)) return
        beaconRunnable?.let { mainHandler.removeCallbacks(it) }
        beaconRunnable = null
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
        try {
            udpSocket?.close()
        } catch (_: Exception) {
        }
        udpSocket = null
        stopNsdService()
        try {
            relayConn?.disconnect()
        } catch (_: Exception) {
        }
        relayConn = null
    }

    fun refreshPeers() {
        val ctx = appContext ?: return
        if (!started.get()) {
            start(ctx)
            return
        }
        ioExecutor.execute {
            pruneStalePeers()
            sendUdpBeacon(ctx)
            probeHotspotGatewayAndManualPeers(ctx)
            if (SystemStateUtils.hasActiveInternet(ctx)) {
                sendRelayPacket(ctx, JSONObject().put("t", "DISCOVER"))
            }
        }
    }

    fun restartRelayForRoomChange() {
        try {
            relayConn?.disconnect()
        } catch (_: Exception) {
        }
        discoveredPeers.clear()
        emitPeers()
        refreshPeers()
    }

    fun fetchPeerState(
        peer: PeerDeviceState,
        pin: String,
        onResult: (PeerDeviceState?) -> Unit
    ) {
        val ctx = appContext ?: run {
            onResult(null)
            return
        }
        if (peer.transport == PeerTransport.LOCAL) {
            onResult(buildLocalPeerState(ctx))
            return
        }
        ioExecutor.execute {
            val lanResult = if (peer.ipAddress.isNotBlank() && peer.port > 0) {
                requestTcpJson(
                    ip = peer.ipAddress,
                    port = peer.port,
                    method = "POST",
                    path = "/state",
                    body = JSONObject().put("pin", pin)
                )?.let { parseStateJson(it, PeerTransport.LAN, peer.ipAddress, peer.port) }
            } else {
                null
            }

            val finalState = lanResult ?: if (SystemStateUtils.hasActiveInternet(ctx)) {
                sendRelayCommandAndWait(ctx, peer.deviceId, pin, "GET_STATE", JSONObject())
            } else {
                null
            }

            if (finalState != null) {
                discoveredPeers[finalState.deviceId] = finalState
                emitPeers()
            }
            mainHandler.post { onResult(finalState) }
        }
    }

    fun sendRemoteCommand(
        peer: PeerDeviceState,
        pin: String,
        command: String,
        payload: JSONObject = JSONObject(),
        onResult: (PeerDeviceState?, String?) -> Unit
    ) {
        val ctx = appContext ?: run {
            onResult(null, "Service unavailable")
            return
        }
        if (peer.transport == PeerTransport.LOCAL) {
            val updated = applyCommandLocally(ctx, command, payload)
            onResult(updated, null)
            return
        }

        ioExecutor.execute {
            var errorMsg: String? = null
            var resultState: PeerDeviceState? = null

            if (peer.ipAddress.isNotBlank() && peer.port > 0) {
                val req = JSONObject(payload.toString())
                    .put("pin", pin)
                    .put("command", command)
                val resp = requestTcpJson(
                    ip = peer.ipAddress,
                    port = peer.port,
                    method = "POST",
                    path = "/command",
                    body = req
                )
                if (resp != null) {
                    if (resp.has("error")) {
                        errorMsg = resp.optString("error")
                    } else {
                        resultState = parseStateJson(resp, PeerTransport.LAN, peer.ipAddress, peer.port)
                    }
                }
            }

            if (resultState == null && errorMsg == null && SystemStateUtils.hasActiveInternet(ctx)) {
                resultState = sendRelayCommandAndWait(ctx, peer.deviceId, pin, command, payload)
                if (resultState == null) {
                    errorMsg = "Peer unreachable"
                }
            } else if (resultState == null && errorMsg == null) {
                errorMsg = "Peer unreachable"
            }

            if (resultState != null) {
                discoveredPeers[resultState.deviceId] = resultState
                emitPeers()
            }
            mainHandler.post { onResult(resultState, errorMsg) }
        }
    }

    // -------------------------------------------------------------------------
    // Local State Serialization & Command Execution
    // -------------------------------------------------------------------------

    fun buildLocalPeerState(context: Context): PeerDeviceState {
        val prefs = PrefsManager(context)
        val schedule = prefs.getScheduleConfig()
        return PeerDeviceState(
            deviceId = prefs.getDeviceId(),
            deviceName = prefs.getDeviceName(),
            transport = PeerTransport.LOCAL,
            ipAddress = getLocalIpv4Address().orEmpty(),
            port = boundPort,
            masterEnabled = prefs.isMasterEnabled(),
            hotspotGuardEnabled = prefs.isHotspotGuardEnabled(),
            mobileDataGuardEnabled = prefs.isMobileDataGuardEnabled(),
            airplaneGuardEnabled = prefs.isAirplaneGuardEnabled(),
            hotspotDelayMinutes = prefs.getHotspotDelayMinutes(),
            mobileDataDelayMinutes = prefs.getMobileDataDelayMinutes(),
            airplaneDelayMinutes = prefs.getAirplaneDelayMinutes(),
            scheduleEnabled = schedule.enabled,
            scheduleOffMinutes = schedule.offMinutesOfDay,
            scheduleOnMinutes = schedule.onMinutesOfDay,
            scheduleOverride = schedule.overrideMode,
            permissionsAllGranted = PermissionUtils.allPermissionsGranted(context),
            isCalibrated = prefs.isCalibrated(),
            lastAiStatus = prefs.getLastAiStatus(),
            isHotspotOn = SystemStateUtils.isHotspotEnabled(context),
            isMobileDataOn = SystemStateUtils.isMobileDataEnabled(context),
            isAirplaneOn = SystemStateUtils.isAirplaneModeOn(context)
        )
    }

    @VisibleForTesting
    internal fun buildLocalStateJson(context: Context): JSONObject {
        val prefs = PrefsManager(context)
        return prefs.exportSyncPayload()
            .put("permissionsAllGranted", PermissionUtils.allPermissionsGranted(context))
            .put("isHotspotOn", SystemStateUtils.isHotspotEnabled(context))
            .put("isMobileDataOn", SystemStateUtils.isMobileDataEnabled(context))
            .put("isAirplaneOn", SystemStateUtils.isAirplaneModeOn(context))
    }

    @VisibleForTesting
    internal fun applyCommandLocally(
        context: Context,
        command: String,
        payload: JSONObject
    ): PeerDeviceState {
        val prefs = PrefsManager(context)
        when (command) {
            "SET_MASTER" -> {
                val enabled = payload.optBoolean("enabled", false)
                if (!enabled || PermissionUtils.allPermissionsGranted(context) ||
                    AutomationScheduler.permissionCheckOverride != null
                ) {
                    prefs.setMasterEnabled(enabled)
                    AutomationScheduler.onMasterToggleChanged(context, enabled)
                }
            }

            "SET_FEATURE_GUARDS" -> {
                if (payload.has("hotspot")) {
                    val v = payload.getBoolean("hotspot")
                    prefs.setHotspotGuardEnabled(v)
                    AutomationScheduler.onFeatureGuardToggled(context, TileTarget.HOTSPOT, v)
                }
                if (payload.has("mobileData")) {
                    val v = payload.getBoolean("mobileData")
                    prefs.setMobileDataGuardEnabled(v)
                    AutomationScheduler.onFeatureGuardToggled(context, TileTarget.MOBILE_DATA, v)
                }
                if (payload.has("airplane")) {
                    val v = payload.getBoolean("airplane")
                    prefs.setAirplaneGuardEnabled(v)
                    AutomationScheduler.onFeatureGuardToggled(context, TileTarget.AIRPLANE_MODE, v)
                }
            }

            "SET_TIMERS" -> {
                if (payload.has("hotspotMin")) {
                    prefs.setHotspotDelayMinutes(payload.getDouble("hotspotMin").toFloat())
                }
                if (payload.has("mobileDataMin")) {
                    prefs.setMobileDataDelayMinutes(payload.getDouble("mobileDataMin").toFloat())
                }
                if (payload.has("airplaneMin")) {
                    prefs.setAirplaneDelayMinutes(payload.getDouble("airplaneMin").toFloat())
                }
            }

            "SET_SCHEDULE" -> {
                val current = prefs.getScheduleConfig()
                val updated = ScheduleConfig(
                    enabled = payload.optBoolean("enabled", current.enabled),
                    offMinutesOfDay = payload.optInt("offMinutes", current.offMinutesOfDay),
                    onMinutesOfDay = payload.optInt("onMinutes", current.onMinutesOfDay),
                    overrideMode = ScheduleOverrideMode.NONE
                )
                ScheduleManager.updateSchedule(context, updated)
            }

            "FORCE_OFF" -> {
                ScheduleManager.forceTurnOffNow(context)
            }

            "FORCE_ON" -> {
                ScheduleManager.forceTurnOnNow(context)
            }

            "CALIBRATE" -> {
                ConnectivityGuardService.instance?.calibrateQuickSettings {
                    val ctx = appContext
                    if (ctx != null && SystemStateUtils.hasActiveInternet(ctx)) {
                        ioExecutor.execute { announceViaRelay(ctx) }
                    }
                }
            }
        }
        return buildLocalPeerState(context)
    }

    @VisibleForTesting
    internal fun parseStateJson(
        obj: JSONObject,
        transport: PeerTransport,
        ip: String = "",
        port: Int = 0
    ): PeerDeviceState? {
        val id = obj.optString("deviceId", "").trim()
        if (id.isEmpty()) return null
        return PeerDeviceState(
            deviceId = id,
            deviceName = obj.optString("deviceName", id),
            transport = transport,
            ipAddress = ip,
            port = port,
            lastSeenMs = System.currentTimeMillis(),
            masterEnabled = obj.optBoolean("masterEnabled", false),
            hotspotGuardEnabled = obj.optBoolean("hotspotGuardEnabled", true),
            mobileDataGuardEnabled = obj.optBoolean("mobileDataGuardEnabled", true),
            airplaneGuardEnabled = obj.optBoolean("airplaneGuardEnabled", true),
            hotspotDelayMinutes = obj.optDouble("hotspotDelayMinutes", 1.0).toFloat(),
            mobileDataDelayMinutes = obj.optDouble("mobileDataDelayMinutes", 1.0).toFloat(),
            airplaneDelayMinutes = obj.optDouble("airplaneDelayMinutes", 3.0).toFloat(),
            scheduleEnabled = obj.optBoolean("scheduleEnabled", false),
            scheduleOffMinutes = obj.optInt("scheduleOffMinutes", 0),
            scheduleOnMinutes = obj.optInt("scheduleOnMinutes", 360),
            scheduleOverride = ScheduleOverrideMode.fromString(obj.optString("scheduleOverride")),
            permissionsAllGranted = obj.optBoolean("permissionsAllGranted", false),
            isCalibrated = obj.optBoolean("isCalibrated", false),
            lastAiStatus = obj.optString("lastAiStatus", "Ready"),
            isHotspotOn = obj.optBoolean("isHotspotOn", false),
            isMobileDataOn = obj.optBoolean("isMobileDataOn", false),
            isAirplaneOn = obj.optBoolean("isAirplaneOn", false)
        )
    }

    // -------------------------------------------------------------------------
    // Embedded Raw TCP HTTP/1.1 Server (No Cleartext Restriction Needed!)
    // -------------------------------------------------------------------------

    private fun startTcpServer() {
        val ss = try {
            ServerSocket(DEFAULT_TCP_PORT).also { boundPort = it.localPort }
        } catch (_: Exception) {
            try {
                ServerSocket(0).also { boundPort = it.localPort }
            } catch (_: Exception) {
                return
            }
        }
        serverSocket = ss

        while (started.get() && !ss.isClosed) {
            try {
                val client = ss.accept()
                ioExecutor.execute { handleTcpClient(client) }
            } catch (_: Exception) {
                if (!started.get() || ss.isClosed) break
            }
        }
    }

    private fun handleTcpClient(socket: Socket) {
        val ctx = appContext ?: return
        socket.use { s ->
            s.soTimeout = 4_000
            val input = BufferedInputStream(s.getInputStream())
            val requestLine = readLineAscii(input) ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 2) return
            val method = parts[0].uppercase()
            val path = parts[1]

            var contentLength = 0
            while (true) {
                val headerLine = readLineAscii(input) ?: break
                if (headerLine.isEmpty()) break
                val colon = headerLine.indexOf(':')
                if (colon > 0) {
                    val key = headerLine.substring(0, colon).trim().lowercase()
                    val value = headerLine.substring(colon + 1).trim()
                    if (key == "content-length") {
                        contentLength = value.toIntOrNull() ?: 0
                    }
                }
            }

            val bodyStr = if (contentLength in 1..65536) {
                val buf = ByteArray(contentLength)
                var read = 0
                while (read < contentLength) {
                    val r = input.read(buf, read, contentLength - read)
                    if (r <= 0) break
                    read += r
                }
                String(buf, 0, read, Charsets.UTF_8)
            } else {
                "{}"
            }

            val reqJson = try {
                JSONObject(bodyStr)
            } catch (_: Exception) {
                JSONObject()
            }

            val prefs = PrefsManager(ctx)
            val (statusCode, responseJson) = when {
                method == "GET" && path == "/ping" -> {
                    200 to JSONObject()
                        .put("deviceId", prefs.getDeviceId())
                        .put("deviceName", prefs.getDeviceName())
                        .put("port", boundPort)
                        .put("roomHash", computeRoomHash(ctx))
                }

                method == "POST" && path == "/register" -> {
                    val peerId = reqJson.optString("deviceId", "")
                    val peerPort = reqJson.optInt("port", DEFAULT_TCP_PORT)
                    val peerIp = s.inetAddress?.hostAddress.orEmpty()
                    if (peerId.isNotEmpty() && peerId != prefs.getDeviceId() && peerIp.isNotEmpty()) {
                        val existing = discoveredPeers[peerId]
                        val updated = (existing ?: PeerDeviceState(
                            deviceId = peerId,
                            deviceName = reqJson.optString("deviceName", peerId),
                            transport = PeerTransport.LAN
                        )).copy(
                            deviceName = reqJson.optString("deviceName", existing?.deviceName ?: peerId),
                            transport = PeerTransport.LAN,
                            ipAddress = peerIp,
                            port = peerPort,
                            lastSeenMs = System.currentTimeMillis()
                        )
                        discoveredPeers[peerId] = updated
                        emitPeers()
                    }
                    200 to JSONObject()
                        .put("deviceId", prefs.getDeviceId())
                        .put("deviceName", prefs.getDeviceName())
                        .put("port", boundPort)
                        .put("roomHash", computeRoomHash(ctx))
                }

                method == "POST" && path == "/state" -> {
                    val pin = reqJson.optString("pin", "")
                    if (!prefs.verifyAdminPin(pin)) {
                        403 to JSONObject().put("error", "Invalid Admin PIN")
                    } else {
                        200 to buildLocalStateJson(ctx)
                    }
                }

                method == "POST" && path == "/command" -> {
                    val pin = reqJson.optString("pin", "")
                    if (!prefs.verifyAdminPin(pin)) {
                        403 to JSONObject().put("error", "Invalid Admin PIN")
                    } else {
                        val cmd = reqJson.optString("command", "")
                        applyCommandLocally(ctx, cmd, reqJson)
                        200 to buildLocalStateJson(ctx)
                    }
                }

                else -> 404 to JSONObject().put("error", "Not found")
            }

            val payloadBytes = responseJson.toString().toByteArray(Charsets.UTF_8)
            val statusText = if (statusCode == 200) "OK" else "Error"
            val header = buildString {
                append("HTTP/1.1 $statusCode $statusText\r\n")
                append("Content-Type: application/json; charset=utf-8\r\n")
                append("Content-Length: ${payloadBytes.size}\r\n")
                append("Connection: close\r\n\r\n")
            }.toByteArray(Charsets.US_ASCII)

            val out = s.getOutputStream()
            out.write(header)
            out.write(payloadBytes)
            out.flush()
        }
    }

    private fun requestTcpJson(
        ip: String,
        port: Int,
        method: String,
        path: String,
        body: JSONObject? = null
    ): JSONObject? {
        return try {
            Socket().use { s ->
                s.connect(InetSocketAddress(ip, port), 1_500)
                s.soTimeout = 3_000
                val bodyBytes = body?.toString()?.toByteArray(Charsets.UTF_8) ?: ByteArray(0)
                val reqHeader = buildString {
                    append("$method $path HTTP/1.1\r\n")
                    append("Host: $ip:$port\r\n")
                    append("Connection: close\r\n")
                    if (body != null) {
                        append("Content-Type: application/json; charset=utf-8\r\n")
                        append("Content-Length: ${bodyBytes.size}\r\n")
                    }
                    append("\r\n")
                }.toByteArray(Charsets.US_ASCII)

                val out = s.getOutputStream()
                out.write(reqHeader)
                if (bodyBytes.isNotEmpty()) {
                    out.write(bodyBytes)
                }
                out.flush()

                val input = BufferedInputStream(s.getInputStream())
                readLineAscii(input) ?: return null
                var contentLength = -1
                while (true) {
                    val line = readLineAscii(input) ?: break
                    if (line.isEmpty()) break
                    val colon = line.indexOf(':')
                    if (colon > 0 && line.substring(0, colon).trim().equals("content-length", true)) {
                        contentLength = line.substring(colon + 1).trim().toIntOrNull() ?: -1
                    }
                }

                val respStr = if (contentLength >= 0) {
                    val buf = ByteArray(contentLength)
                    var read = 0
                    while (read < contentLength) {
                        val r = input.read(buf, read, contentLength - read)
                        if (r <= 0) break
                        read += r
                    }
                    String(buf, 0, read, Charsets.UTF_8)
                } else {
                    val baos = ByteArrayOutputStream()
                    val buf = ByteArray(1024)
                    while (true) {
                        val r = input.read(buf)
                        if (r <= 0) break
                        baos.write(buf, 0, r)
                    }
                    baos.toString(Charsets.UTF_8.name())
                }
                JSONObject(respStr)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun readLineAscii(input: BufferedInputStream): String? {
        val baos = ByteArrayOutputStream()
        var sawAny = false
        while (true) {
            val b = input.read()
            if (b == -1) {
                return if (sawAny) baos.toString(Charsets.UTF_8.name()).trimEnd('\r') else null
            }
            sawAny = true
            if (b == '\n'.code) {
                return baos.toString(Charsets.UTF_8.name()).trimEnd('\r')
            }
            baos.write(b)
            if (baos.size() > 8192) break
        }
        return baos.toString(Charsets.UTF_8.name()).trimEnd('\r')
    }

    // -------------------------------------------------------------------------
    // LAN UDP Beacon, NSD Discovery & Hotspot Gateway Probe
    // -------------------------------------------------------------------------

    private fun startUdpDiscoveryListener() {
        val ctx = appContext ?: return
        val sock = try {
            DatagramSocket(null).apply {
                reuseAddress = true
                broadcast = true
                bind(InetSocketAddress(UDP_DISCOVERY_PORT))
            }
        } catch (_: Exception) {
            return
        }
        udpSocket = sock

        val buf = ByteArray(2048)
        while (started.get() && !sock.isClosed) {
            try {
                val packet = DatagramPacket(buf, buf.size)
                sock.receive(packet)
                val senderIp = packet.address?.hostAddress.orEmpty()
                if (senderIp.isEmpty() || senderIp == getLocalIpv4Address()) continue

                val msg = String(packet.data, 0, packet.length, Charsets.UTF_8)
                val json = JSONObject(msg)
                val prefs = PrefsManager(ctx)
                val id = json.optString("id", "")
                val rh = json.optString("rh", "")
                if (id.isNotEmpty() && id != prefs.getDeviceId() && rh == computeRoomHash(ctx)) {
                    val port = json.optInt("port", DEFAULT_TCP_PORT)
                    val name = json.optString("name", id)
                    upsertLanPeer(ctx, id, name, senderIp, port)
                }
            } catch (_: Exception) {
                if (!started.get() || sock.isClosed) break
            }
        }
    }

    private fun sendUdpBeacon(context: Context) {
        val prefs = PrefsManager(context)
        val payload = JSONObject()
            .put("t", "LG_HELLO")
            .put("id", prefs.getDeviceId())
            .put("name", prefs.getDeviceName())
            .put("port", boundPort)
            .put("rh", computeRoomHash(context))
            .toString()
            .toByteArray(Charsets.UTF_8)

        val targets = mutableSetOf<InetAddress>()
        try {
            targets.add(InetAddress.getByName("255.255.255.255"))
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val nif = interfaces.nextElement()
                if (!nif.isUp || nif.isLoopback) continue
                for (ifAddr in nif.interfaceAddresses) {
                    ifAddr.broadcast?.let { targets.add(it) }
                }
            }
        } catch (_: Exception) {
        }

        try {
            DatagramSocket().use { ds ->
                ds.broadcast = true
                for (target in targets) {
                    try {
                        ds.send(DatagramPacket(payload, payload.size, target, UDP_DISCOVERY_PORT))
                    } catch (_: Exception) {
                    }
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun probeHotspotGatewayAndManualPeers(context: Context) {
        val prefs = PrefsManager(context)
        val candidates = mutableSetOf<Pair<String, Int>>()

        try {
            val cm = context.getSystemService(ConnectivityManager::class.java)
            val active = cm?.activeNetwork
            val props = if (active != null) cm.getLinkProperties(active) else null
            props?.routes?.forEach { route ->
                val gw = route.gateway
                if (gw is Inet4Address && !gw.isLoopbackAddress) {
                    gw.hostAddress?.let { candidates.add(it to DEFAULT_TCP_PORT) }
                }
            }
        } catch (_: Exception) {
        }

        for (addr in prefs.getManualPeerAddresses()) {
            val parts = addr.split(":")
            val ip = parts[0].trim()
            val port = parts.getOrNull(1)?.trim()?.toIntOrNull() ?: DEFAULT_TCP_PORT
            if (ip.isNotEmpty()) {
                candidates.add(ip to port)
            }
        }

        val registerBody = JSONObject()
            .put("deviceId", prefs.getDeviceId())
            .put("deviceName", prefs.getDeviceName())
            .put("port", boundPort)
            .put("roomHash", computeRoomHash(context))

        val localIp = getLocalIpv4Address()
        for ((ip, port) in candidates) {
            if (ip == localIp) continue
            val resp = requestTcpJson(ip, port, "POST", "/register", registerBody) ?: continue
            val peerId = resp.optString("deviceId", "")
            val peerName = resp.optString("deviceName", peerId)
            val peerPort = resp.optInt("port", port)
            if (peerId.isNotEmpty() && peerId != prefs.getDeviceId()) {
                upsertLanPeer(context, peerId, peerName, ip, peerPort)
            }
        }
    }

    private fun upsertLanPeer(
        context: Context,
        deviceId: String,
        deviceName: String,
        ip: String,
        port: Int
    ) {
        val prefs = PrefsManager(context)
        val stateJson = requestTcpJson(
            ip = ip,
            port = port,
            method = "POST",
            path = "/state",
            body = JSONObject().put("pin", prefs.getAdminPin())
        )
        val parsed = if (stateJson != null && !stateJson.has("error")) {
            parseStateJson(stateJson, PeerTransport.LAN, ip, port)
        } else {
            null
        }

        val peer = parsed ?: (discoveredPeers[deviceId]?.copy(
            deviceName = deviceName,
            transport = PeerTransport.LAN,
            ipAddress = ip,
            port = port,
            lastSeenMs = System.currentTimeMillis()
        ) ?: PeerDeviceState(
            deviceId = deviceId,
            deviceName = deviceName,
            transport = PeerTransport.LAN,
            ipAddress = ip,
            port = port
        ))
        discoveredPeers[deviceId] = peer
        emitPeers()
    }

    private fun startNsdService() {
        val ctx = appContext ?: return
        val mgr = ctx.getSystemService(NsdManager::class.java) ?: return
        nsdManager = mgr
        val prefs = PrefsManager(ctx)

        val serviceInfo = NsdServiceInfo().apply {
            serviceName = "LinkGuard-${prefs.getDeviceId().takeLast(4)}"
            serviceType = NSD_SERVICE_TYPE
            port = boundPort
        }

        val regListener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {}
            override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {}
            override fun onServiceUnregistered(info: NsdServiceInfo) {}
            override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) {}
        }
        registrationListener = regListener

        val discListener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {}
            override fun onServiceFound(service: NsdServiceInfo) {
                if (!service.serviceType.contains("linkguard")) return
                if (service.serviceName == serviceInfo.serviceName) return
                @Suppress("DEPRECATION")
                try {
                    mgr.resolveService(service, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(si: NsdServiceInfo, errorCode: Int) {}
                        override fun onServiceResolved(resolved: NsdServiceInfo) {
                            @Suppress("DEPRECATION")
                            val host = resolved.host?.hostAddress ?: return
                            val port = resolved.port
                            if (host == getLocalIpv4Address()) return
                            ioExecutor.execute {
                                val ping = requestTcpJson(host, port, "GET", "/ping") ?: return@execute
                                val peerId = ping.optString("deviceId", "")
                                val peerName = ping.optString("deviceName", peerId)
                                val rh = ping.optString("roomHash", "")
                                if (peerId.isNotEmpty() && peerId != prefs.getDeviceId() && rh == computeRoomHash(ctx)) {
                                    upsertLanPeer(ctx, peerId, peerName, host, port)
                                }
                            }
                        }
                    })
                } catch (_: Exception) {
                }
            }

            override fun onServiceLost(service: NsdServiceInfo) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
        }
        discoveryListener = discListener

        try {
            mgr.registerService(serviceInfo, NsdManager.PROTOCOL_DNS_SD, regListener)
            mgr.discoverServices(NSD_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discListener)
        } catch (_: Exception) {
        }
    }

    private fun stopNsdService() {
        val mgr = nsdManager ?: return
        registrationListener?.let {
            try {
                mgr.unregisterService(it)
            } catch (_: Exception) {
            }
        }
        discoveryListener?.let {
            try {
                mgr.stopServiceDiscovery(it)
            } catch (_: Exception) {
            }
        }
        registrationListener = null
        discoveryListener = null
    }

    // -------------------------------------------------------------------------
    // Zero-Database Cross-Network P2P Relay (HTTPS SSE + POST via ntfy.sh)
    // -------------------------------------------------------------------------

    private fun startRelayLoop() {
        while (started.get()) {
            val ctx = appContext ?: break
            if (!SystemStateUtils.hasActiveInternet(ctx)) {
                try {
                    Thread.sleep(5_000L)
                } catch (_: InterruptedException) {
                    break
                }
                continue
            }

            var conn: HttpURLConnection? = null
            try {
                val topic = computeRelayTopic(ctx)
                val url = URL("$NTFY_BASE_URL/$topic/json")
                conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 10_000
                    readTimeout = 65_000
                }
                relayConn = conn

                if (conn.responseCode in 200..299) {
                    ioExecutor.execute { announceViaRelay(ctx) }
                    BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { reader ->
                        while (started.get()) {
                            val line = reader.readLine() ?: break
                            if (line.isBlank()) continue
                            handleRelaySseLine(ctx, line)
                        }
                    }
                }
            } catch (_: Exception) {
            } finally {
                try {
                    conn?.disconnect()
                } catch (_: Exception) {
                }
                relayConn = null
            }

            if (started.get()) {
                try {
                    Thread.sleep(4_000L)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }
    }

    private fun handleRelaySseLine(context: Context, line: String) {
        try {
            val envelope = JSONObject(line)
            if (envelope.optString("event") != "message") return
            val rawMessage = envelope.optString("message", "")
            if (rawMessage.isBlank()) return
            val packet = JSONObject(rawMessage)
            val prefs = PrefsManager(context)
            val selfId = prefs.getDeviceId()
            val senderId = packet.optString("senderId", "")
            if (senderId.isBlank() || senderId == selfId) return

            when (packet.optString("t")) {
                "DISCOVER" -> {
                    announceViaRelay(context)
                }

                "HELLO_STATE" -> {
                    val stateObj = packet.optJSONObject("state") ?: return
                    val parsed = parseStateJson(stateObj, PeerTransport.RELAY) ?: return
                    val existing = discoveredPeers[parsed.deviceId]
                    val merged = if (existing?.transport == PeerTransport.LAN &&
                        System.currentTimeMillis() - existing.lastSeenMs < 45_000L
                    ) {
                        parsed.copy(
                            transport = PeerTransport.LAN,
                            ipAddress = existing.ipAddress,
                            port = existing.port
                        )
                    } else {
                        parsed
                    }
                    discoveredPeers[merged.deviceId] = merged
                    emitPeers()
                }

                "CMD" -> {
                    val targetId = packet.optString("targetId", "")
                    if (targetId != selfId) return
                    val pin = packet.optString("pin", "")
                    if (!prefs.verifyAdminPin(pin)) return
                    val reqId = packet.optString("reqId", "")
                    val cmd = packet.optString("cmd", "")
                    val payload = packet.optJSONObject("payload") ?: JSONObject()

                    if (cmd != "GET_STATE") {
                        applyCommandLocally(context, cmd, payload)
                    }

                    val ack = JSONObject()
                        .put("t", "ACK_STATE")
                        .put("reqId", reqId)
                        .put("state", buildLocalStateJson(context))
                    sendRelayPacket(context, ack)
                }

                "ACK_STATE" -> {
                    val reqId = packet.optString("reqId", "")
                    val stateObj = packet.optJSONObject("state") ?: return
                    val parsed = parseStateJson(stateObj, PeerTransport.RELAY) ?: return
                    discoveredPeers[parsed.deviceId] = parsed
                    emitPeers()
                    pendingRelayAcks.remove(reqId)?.let { waiter ->
                        waiter.result = parsed
                        waiter.latch.countDown()
                    }
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun announceViaRelay(context: Context) {
        val packet = JSONObject()
            .put("t", "HELLO_STATE")
            .put("state", buildLocalStateJson(context))
        sendRelayPacket(context, packet)
    }

    private fun sendRelayCommandAndWait(
        context: Context,
        targetId: String,
        pin: String,
        command: String,
        payload: JSONObject
    ): PeerDeviceState? {
        val reqId = UUID.randomUUID().toString().take(8)
        val waiter = AckWaiter()
        pendingRelayAcks[reqId] = waiter

        val packet = JSONObject()
            .put("t", "CMD")
            .put("reqId", reqId)
            .put("targetId", targetId)
            .put("pin", pin)
            .put("cmd", command)
            .put("payload", payload)

        val sent = sendRelayPacket(context, packet)
        if (!sent) {
            pendingRelayAcks.remove(reqId)
            return null
        }

        waiter.latch.await(4_500L, TimeUnit.MILLISECONDS)
        pendingRelayAcks.remove(reqId)
        return waiter.result
    }

    private fun sendRelayPacket(context: Context, packet: JSONObject): Boolean {
        val prefs = PrefsManager(context)
        packet.put("senderId", prefs.getDeviceId())
        var conn: HttpURLConnection? = null
        return try {
            val topic = computeRelayTopic(context)
            val url = URL("$NTFY_BASE_URL/$topic")
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 5_000
                readTimeout = 5_000
                doOutput = true
                setRequestProperty("Content-Type", "text/plain; charset=utf-8")
            }
            conn.outputStream.use { os ->
                os.write(packet.toString().toByteArray(Charsets.UTF_8))
                os.flush()
            }
            conn.responseCode in 200..299
        } catch (_: Exception) {
            false
        } finally {
            conn?.disconnect()
        }
    }

    private fun schedulePeriodicBeacon() {
        beaconRunnable?.let { mainHandler.removeCallbacks(it) }
        val runnable = object : Runnable {
            override fun run() {
                if (!started.get()) return
                val ctx = appContext
                if (ctx != null) {
                    ioExecutor.execute {
                        pruneStalePeers()
                        sendUdpBeacon(ctx)
                        probeHotspotGatewayAndManualPeers(ctx)
                    }
                }
                mainHandler.postDelayed(this, 12_000L)
            }
        }
        beaconRunnable = runnable
        mainHandler.postDelayed(runnable, 2_000L)
    }

    private fun pruneStalePeers() {
        val now = System.currentTimeMillis()
        var removed = false
        val iter = discoveredPeers.entries.iterator()
        while (iter.hasNext()) {
            val entry = iter.next()
            if (now - entry.value.lastSeenMs > PEER_STALE_MS) {
                iter.remove()
                removed = true
            }
        }
        if (removed) emitPeers()
    }

    private fun emitPeers() {
        _peers.value = discoveredPeers.values.sortedBy { it.deviceName.lowercase() }
    }

    private fun computeRoomHash(context: Context): String {
        val prefs = PrefsManager(context)
        return sha256Hex("${prefs.getP2pRoomCode()}:${prefs.getAdminPin()}").take(12)
    }

    private fun computeRelayTopic(context: Context): String {
        val prefs = PrefsManager(context)
        return "lg_p2p_${sha256Hex("${prefs.getP2pRoomCode()}:${prefs.getAdminPin()}").take(20)}"
    }

    private fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun getLocalIpv4Address(): String? {
        return try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val nif = interfaces.nextElement()
                if (!nif.isUp || nif.isLoopback) continue
                val addrs = nif.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        return addr.hostAddress
                    }
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }
}
