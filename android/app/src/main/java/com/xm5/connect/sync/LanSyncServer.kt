package com.xm5.connect.sync

import com.xm5.connect.data.Xm5Database
import com.xm5.connect.data.AnalyticsRepository
import com.xm5.connect.data.HistorySources
import com.xm5.connect.data.publishHistory
import com.xm5.connect.data.pcMusic
import com.xm5.connect.data.publishMusic
import com.xm5.connect.data.pcObservation
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.LinkProperties
import com.xm5.connect.bluetooth.RealXm5Repository
import com.xm5.connect.sessionPrefs
import com.xm5.connect.model.ConnectionState
import org.json.JSONObject
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.first
import com.xm5.connect.model.AmbientSoundMode
import com.xm5.connect.model.ConnectionQualityMode
import com.xm5.connect.model.EqPreset
import com.xm5.connect.ui.model.EqLibrary
import com.xm5.connect.model.HeadphoneRepository
import com.xm5.connect.model.SpeakToChatDuration
import com.xm5.connect.model.SpeakToChatSensitivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.java_websocket.WebSocket
import org.java_websocket.handshake.ClientHandshake
import org.java_websocket.server.WebSocketServer
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.util.Collections

/**
 * Live observable state of the Android Phase 4 LAN WebSocket sync & control arbitration server.
 */
data class LanSyncState(
    val isRunning: Boolean = false,
    val localIpAddress: String = "127.0.0.1",
    val port: Int = LanSyncServer.DEFAULT_PORT,
    val connectedClients: Int = 0,
    val controlHolder: ControlHolder = ControlHolder.PHONE,
    val lastSyncMessage: String = "局域网协同服务未启动",
    val forwardNotificationsToPc: Boolean = true,
    val active: Boolean = false,
    val moving: Boolean = false,
    val paired: Boolean = false,
    val pairingCode: String? = null,
    val errorMessage: String? = null
)

internal enum class LinkDecision { MIRROR_PC, FINISH_PC, KEEP_PHONE, RECOVER_PHONE }

internal data class QualityRecovery(val headset: String?, val startedAt: Long, val triedPc: Boolean = false) {
    fun active(target: String?, now: Long) =
        headset != null && headset == target && now - startedAt in 0L until 45_000L

    fun pollAudio(target: String?, now: Long) = active(target, now) && now - startedAt < 10_000L
}

internal fun decideLink(
    pcReady: Boolean, pcConnecting: Boolean, phoneReady: Boolean, yielded: Boolean, canRecover: Boolean
): LinkDecision = when {
    pcReady -> LinkDecision.MIRROR_PC
    phoneReady -> LinkDecision.KEEP_PHONE
    pcConnecting -> LinkDecision.FINISH_PC
    yielded && canRecover -> LinkDecision.RECOVER_PHONE
    else -> LinkDecision.KEEP_PHONE
}

class LanSyncServer(
    private val context: Context?,
    private val repository: HeadphoneRepository,
    private val port: Int = DEFAULT_PORT,
    private val real: RealXm5Repository? = null,
    private val address: () -> String? = { null },
    private val eligible: () -> Boolean = { false },
    private val paused: () -> Boolean = { false },
    private val releasePhone: () -> Unit = {},
    private val connectPhone: () -> Unit = {},
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val analytics: AnalyticsRepository? = null
) {

    companion object {
        const val DEFAULT_PORT = 18556
    }

    private val pairing = context?.getSharedPreferences("xm5_lan_pair", Context.MODE_PRIVATE)
    private val sessionPrefs = context?.sessionPrefs()
    private val recovery = MutableStateFlow(QualityRecovery(
        sessionPrefs?.getString("qualityHeadset", null),
        sessionPrefs?.getLong("qualityTime", 0L) ?: 0L,
        sessionPrefs?.getBoolean("qualityTriedPc", false) ?: false
    ))
    internal val qualityRecovery = recovery.asStateFlow()

    init {
        real?.onQualityChanging = {
            beginQualityRecovery()
            sendFeature(JSONObject().put("op", "qualityChanging"))
        }
    }

    val recoveringQuality: Boolean
        get() = recovery.value.active(address(), System.currentTimeMillis())

    // Keep the short window across an OS restart of the foreground service.
    // Only reconnect and read state. Never persist or replay the requested value.
    @Synchronized private fun beginQualityRecovery() {
        val target = address() ?: return
        recovery.value = QualityRecovery(target, System.currentTimeMillis())
        sessionPrefs?.edit()?.putString("qualityHeadset", target)?.putLong("qualityTime", recovery.value.startedAt)
            ?.remove("qualityTriedPc")?.apply()
    }

    @Synchronized fun cancelQualityRecovery() {
        recovery.value = QualityRecovery(null, 0L)
        sessionPrefs?.edit()?.remove("qualityHeadset")?.remove("qualityTime")?.remove("qualityTriedPc")?.apply()
    }

    @Synchronized fun tryRestoreComputer(): Boolean {
        if (!bound || !negotiated.value || boundAddress != address() || syncState.value.moving ||
            !recoveringQuality || recovery.value.triedPc || yielded ||
            real?.state?.value?.connectionState == ConnectionState.CONNECTED) return false
        recovery.value = recovery.value.copy(triedPc = true)
        sessionPrefs?.edit()?.putBoolean("qualityTriedPc", true)?.apply()
        transfer(ControlHolder.PC, recovering = true)
        return true
    }

    private val negotiated = MutableStateFlow(false)
    private val _syncState = MutableStateFlow(
        LanSyncState(
            localIpAddress = resolveLocalIpv4Address(),
            port = port
        )
    )
    val syncState: StateFlow<LanSyncState> = _syncState.asStateFlow()

    @Volatile private var server: PairedServer? = null
    private var history: Job? = null
    private var startup: Job? = null
    private var watch: Job? = null
    @Volatile private var move: Job? = null
    @Volatile var yielded = false
        private set
    // Signalling can be slower than A2DP on unlock. Authorization alone is
    // insufficient: wait for a decision about the same headset.
    suspend fun awaitDecision() {
        if (!waitingForComputer) return
        withTimeoutOrNull(3200L) { negotiated.first { it } }
    }

    fun restoreOwner() {
        if (bound || yielded || pairing?.contains("peer") != true) return
        val headset = address() ?: return
        if (pairing.getString("pcHeadset", null) != headset) return
        yielded = true
        _syncState.update { it.copy(controlHolder = ControlHolder.PC) }
    }

    fun clearOfflineOwner() {
        if (bound) return
        yielded = false
        pairing?.edit()?.remove("pcHeadset")?.apply()
        _syncState.update { it.copy(controlHolder = ControlHolder.PHONE) }
    }

    @Volatile var features: ((JSONObject) -> Unit)? = null
    fun sendFeature(packet: JSONObject) =
        bound && boundAddress == address() && server?.send(packet) == true

    private val presets by lazy { context?.let { EqLibrary.get(it) } }
    @Volatile private var eqLinked = false

    private fun sendPreset(item: JSONObject) {
        if (eqLinked) sendFeature(JSONObject().put("op", "eqEntry").put("item", item))
    }

    @Volatile private var bound = false
    @Volatile private var linkId = 0L
    @Volatile private var boundAddress: String? = null
    private var onSessionSyncReceived: ((String) -> Unit)? = null

    fun setOnSessionSyncReceived(callback: ((String) -> Unit)?) {
        onSessionSyncReceived = callback
    }

    private fun status(message: String, code: String? = null) {
        _syncState.update { it.copy(lastSyncMessage = message, pairingCode = code,
            paired = context?.getSharedPreferences("xm5_lan_pair", 0)?.contains("peer") == true) }
    }

    private var networkObserver: ConnectivityManager.NetworkCallback? = null

    private fun watchWifi(app: Context, ws: PairedServer) {
        val manager = app.getSystemService(ConnectivityManager::class.java) ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            var current: Network? = null
            var local: String? = null

            override fun onLinkPropertiesChanged(network: Network, props: LinkProperties) {
                if (server !== ws) return
                val address = props.linkAddresses.map { it.address }.filterIsInstance<Inet4Address>()
                    .firstOrNull { it.isSiteLocalAddress }?.hostAddress ?: return
                if (local != null && local != address) ws.networkLost()
                local = address
                current = network
                _syncState.update { it.copy(localIpAddress = address) }
            }

            override fun onLost(network: Network) {
                if (server !== ws || network != current) return
                local = null
                current = null
                ws.networkLost()
                _syncState.update { it.copy(localIpAddress = "—") }
            }
        }
        try {
            val wifi = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build()
            manager.registerNetworkCallback(wifi, callback)
            networkObserver = callback
        } catch (_: RuntimeException) {
            // NSD and the normal WebSocket heartbeat can still recover the link.
        }
    }

    fun startServer() {
        val app = context ?: return
        if (server != null || startup?.isActive == true) return
        startup = scope.launch {
            try {
                val ws = PairedServer(app, port, ::status, ::receive, ::offline)
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                server = ws
                ws.start()
                watchWifi(app, ws)
                _syncState.update { it.copy(isRunning = true, localIpAddress = resolveLocalIpv4Address(), errorMessage = null) }
                real?.onReport = { frame ->
                    if (bound && boundAddress == address() && !yielded && _syncState.value.active)
                        ws.send(packet("frame", frame.dataType, frame.payload))
                }
                watch = scope.launch {
                    (real?.state ?: repository.state).collect { state ->
                        if (bound && boundAddress != address()) {
                            offline()
                            send("mismatch")
                        }
                        if (bound && !yielded && !syncState.value.moving) {
                            val active = state.connectionState == ConnectionState.CONNECTED && state.ambientReported
                            if (active != syncState.value.active) phoneState()
                        }
                    }
                }
            } catch (e: java.security.GeneralSecurityException) {
                status("无法启动加密服务 · " + e.javaClass.simpleName)
            } catch (e: java.io.IOException) {
                status("协同启动失败 · " + e.message)
            }
        }
    }

    fun stopServer() {
        startup?.cancel()
        networkObserver?.let {
            runCatching { context?.getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(it) }
        }
        networkObserver = null
        watch?.cancel()
        real?.onReport = null
        val old = server
        server = null
        offline()
        _syncState.update { it.copy(isRunning = false, pairingCode = null, lastSyncMessage = "协同已停止") }
        if (old != null) scope.launch { old.shutdown() }
    }

    fun confirmPair(accept: Boolean) { server?.confirm(accept) }
    fun forget() {
        server?.forget()
        clearOfflineOwner()
    }

    fun scan(address: String) {
        val match = Regex("xm5://([0-9.]{7,15}):([0-9]{4,5})/([0-9a-f]{32})").matchEntire(address)
        if (match == null) { status("二维码无效"); return }
        val (host, number, nonce) = match.destructured
        scope.launch {
            try {
                val ip = java.net.InetAddress.getByName(host)
                if (!ip.isSiteLocalAddress || number.toInt() !in 1024..65535) {
                    status("不是有效的局域网地址")
                    return@launch
                }
                val data = nonce.toByteArray()
                java.net.DatagramSocket().use {
                    it.send(java.net.DatagramPacket(data, data.size, ip, number.toInt()))
                }
                status("已联系电脑，请核对配对码")
            } catch (e: java.io.IOException) {
                status("扫码连接失败 · " + e.message)
            }
        }
    }

    private fun send(op: String) = server?.send(JSONObject().put("op", op)) == true

    @Synchronized private fun offline() {
        negotiated.value = false
        bound = false
        cancelCommands()
        eqLinked = false
        presets?.publish = null
        history?.cancel()
        history = null
        features?.invoke(JSONObject().put("op","left"))
        boundAddress = null
        linkId++
        move?.cancel()
        if (real?.relay != null) real.endMirror()
        _syncState.update { it.copy(connectedClients = 0, moving = false, active = false,
            lastSyncMessage = "协同已断开，未重发指令") }
    }

    @Synchronized private fun phoneState() {
        if (!bound || yielded || !negotiated.value) return
        val current = real?.state?.value ?: return
        val active = current.connectionState == ConnectionState.CONNECTED && current.ambientReported
        _syncState.update { it.copy(controlHolder = ControlHolder.PHONE, active = active, moving = false,
            lastSyncMessage = if (active) "手机直连 · 电脑遥控" else "等待手机连接耳机") }
        if (!active) { send("idle"); return }
        send("phone")
        real.reports().forEach { server?.send(packet("frame", it.dataType, it.payload)) }
    }

    private val nextRequest = java.util.concurrent.atomic.AtomicLong()
    private val pending = java.util.concurrent.ConcurrentHashMap<Long, kotlinx.coroutines.CompletableDeferred<Boolean>>()
    @Volatile private var confirmsCommands = false

    private fun cancelCommands() {
        pending.values.forEach { it.complete(false) }
        pending.clear()
    }

    private suspend fun relayCommand(cmd: com.xm5.connect.protocol.V2Command, session: Long): Boolean {
        if (session != linkId || !yielded || syncState.value.moving || cmd.queryId() == null) return false
        val id = nextRequest.incrementAndGet()
        val reply = kotlinx.coroutines.CompletableDeferred<Boolean>()
        pending[id] = reply
        return try {
            if (!sendFeature(packet("command", cmd.dataType, cmd.payload).put("id", id))) false
            else if (!confirmsCommands) true // Legacy Windows peers still mirror their reports.
            else withTimeoutOrNull(7000) { reply.await() } == true
        } finally {
            pending.remove(id)
        }
    }

    @Synchronized private fun pcReady() {
        if (!bound) return
        move?.cancel()
        yielded = true
        val session = linkId
        pairing?.edit()?.putString("pcHeadset", boundAddress)?.apply()
        val listening = !paused()
        if (listening) real?.beginMirror { cmd -> relayCommand(cmd, session) }
        _syncState.update { it.copy(controlHolder = ControlHolder.PC, active = true,
            moving = false, lastSyncMessage = if (listening) "电脑直连 · 手机遥控" else "电脑直连 · 手机已暂停") }
        send("snapshot")
    }

    @Synchronized fun pauseMirror() {
        if (!yielded || real?.relay == null) return
        cancelCommands()
        real.endMirror()
        status("电脑直连 · 手机已暂停")
    }

    @Synchronized fun resumeMirror(): Boolean {
        if (!bound || !yielded || !syncState.value.active || syncState.value.moving || paused()) return false
        if (real?.relay == null) pcReady()
        return true
    }

    @Synchronized private fun transfer(target: ControlHolder, recovering: Boolean = false) {
        if (!bound || syncState.value.moving) return
        if (syncState.value.active && syncState.value.controlHolder == target) return
        if (target == ControlHolder.PHONE && !eligible()) {
            send("error")
            status("请先在手机恢复耳机连接")
            return
        }
        cancelCommands()
        _syncState.update { it.copy(moving = true, lastSyncMessage = "正在交接设置连接") }
        if (target == ControlHolder.PC) {
            yielded = true
            releasePhone()
            send(if (recovering) "restore" else "take")
        } else {
            send("release")
        }
        move = scope.launch {
            delay(9000)
            if (bound && syncState.value.moving) {
                status("交接尚未确认，正在核对实际连接")
                send("probe")
                delay(6000)
                if (bound && syncState.value.moving) {
                    // Re-negotiate the actual owner. Never guess or replay a SET.
                    server?.disconnectPeer()
                }
            }
        }
    }

    @Synchronized private fun reclaim(restorePc: Boolean) {
        if (!bound) return
        val session = linkId
        move?.cancel()
        if (real?.relay != null) real.endMirror()
        pairing?.edit()?.remove("pcHeadset")?.apply()
        yielded = false
        _syncState.update { it.copy(active = false, moving = true, controlHolder = ControlHolder.PHONE,
            lastSyncMessage = "等待手机读回耳机状态") }
        move = scope.launch {
            if (eligible()) withContext(Dispatchers.Main) { connectPhone() }
            val ready = eligible() && withTimeoutOrNull(14000) {
                val actual = real!!.state.first { it.connectionState is ConnectionState.ERROR ||
                    (it.connectionState == ConnectionState.CONNECTED && it.ambientReported) }
                actual.connectionState == ConnectionState.CONNECTED
            } == true
            if (!bound || session != linkId) return@launch
            if (ready) phoneState() else {
                withContext(Dispatchers.Main) {
                    if (!bound || session != linkId) return@withContext
                    releasePhone()
                    _syncState.update { it.copy(moving = false) }
                    if (restorePc) transfer(ControlHolder.PC, true)
                    else if (!tryRestoreComputer()) { phoneState(); status("恢复失败，请手动重试") }
                }
            }
        }
    }

    // Serialize ownership changes with the phone's Bluetooth callbacks. A
    // queued decision for a previous Wi-Fi session must never stop a new dial.
    @Synchronized private fun join(session: Long, direct: Boolean, pcConnecting: Boolean) {
        if (!bound || session != linkId || boundAddress != address() || real == null) return
        val state = real.state.value
        val phoneReady = !yielded && state.connectionState == ConnectionState.CONNECTED && state.ambientReported
        val decision = decideLink(direct, pcConnecting, phoneReady, yielded, eligible())
        android.util.Log.i("XM5Link", "join " + decision.name)
        if (decision == LinkDecision.MIRROR_PC || decision == LinkDecision.FINISH_PC) yielded = true
        negotiated.value = true
        when (decision) {
            LinkDecision.MIRROR_PC -> {
                releasePhone()
                pcReady()
            }
            LinkDecision.FINISH_PC -> transfer(ControlHolder.PC)
            LinkDecision.RECOVER_PHONE -> reclaim(false)
            LinkDecision.KEEP_PHONE -> {
                yielded = false
                pairing?.edit()?.remove("pcHeadset")?.apply()
                phoneState()
            }
        }
    }

    val waitingForComputer: Boolean
        get() = !negotiated.value && pairing?.contains("peer") == true

    private fun receive(msg: JSONObject) {
        val op = msg.optString("op")
        if (op == "sync") {
            if (bound) return
            _syncState.update { it.copy(connectedClients = 1, paired = true) }
            if (real == null || address().isNullOrBlank() || !address().equals(msg.optString("address"), true)) {
                status("请选择同一副耳机后重新连接协同")
                send("mismatch")
                return
            }
            confirmsCommands = msg.optBoolean("commandAck")
            boundAddress = address()
            bound = true
            features?.invoke(JSONObject().put("op","joined"))
            val session = linkId
            scope.launch(Dispatchers.Main) {
                join(session, msg.optBoolean("direct"), msg.optBoolean("connecting"))
            }
            return
        }
        if (!bound || boundAddress != address()) return
        when (op) {
            "qualityChanging" -> if (yielded && !syncState.value.moving) beginQualityRecovery()
            "checkState" -> {
                val current = syncState.value
                val result = JSONObject().put("op", "stateResult").put("seq", msg.optLong("seq"))
                if (!current.moving && current.active && real != null) {
                    val frames = real.reports()
                    if (yielded != msg.optBoolean("direct")) {
                        // Control changed while the other endpoint missed a handoff.
                        if (yielded) send("snapshot") else phoneState()
                    } else if (!(yielded && paused()) && stateSignature(frames) != msg.optLong("signature", -1)) {
                        if (yielded) {
                            result.put("resend", true)
                        } else {
                            for (frame in frames) {
                                sendFeature(packet("frame", frame.dataType, frame.payload).put("snapshot", true))
                            }
                        }
                    }
                }
                sendFeature(result)
            }
            "eqOpen" -> {
                val library = presets ?: return
                eqLinked = true
                library.publish = ::sendPreset
                library.snapshot().forEach(::sendPreset)
                send("eqReady")
            }
            "eqEntry" -> if (eqLinked) msg.optJSONObject("item")?.let { presets?.merge(it) }
            "historyOpen5" -> {
                val headset = boundAddress ?: return
                val session = linkId
                val database = Xm5Database.getInstance(requireNotNull(context))
                history?.cancel()
                history = scope.launch {
                    if (session != linkId || !sendFeature(JSONObject().put("op","historyReady5").put("clock",System.currentTimeMillis()).put("address",headset))) return@launch
                    if (msg.optBoolean("music")) launch {
                        database.musicDao().publishMusic(headset) { session == linkId && sendFeature(it) }
                    }
                    val sources = analytics?.bindComputer(headset, msg.optString("pcName")) ?: HistorySources(headset)
                    database.xm5Dao().publishHistory(sources) { session == linkId && sendFeature(it) }
                }
            }
            "coverCheck", "coverData" -> {
                val headset = boundAddress ?: return
                val session = linkId
                if (history == null || msg.optString("address") != headset) return
                scope.launch {
                    try {
                        val reply = com.xm5.connect.data.AlbumArt.exchange(requireNotNull(context), headset, msg)
                        if (reply != null && session == linkId) sendFeature(reply)
                    } catch (_: IllegalArgumentException) {
                        // Ignore malformed image data without dropping the settings connection.
                    } catch (_: java.io.IOException) {
                        status("封面缓存暂不可用")
                    }
                }
            }
            "music5" -> {
                val headset = boundAddress ?: return
                if (history == null || msg.optString("address") != headset) return
                val rows = msg.optJSONArray("rows") ?: return
                if (rows.length() !in 1..4) return
                val plays = (0 until rows.length()).mapNotNull { i ->
                    rows.optJSONObject(i)?.let { pcMusic(it, headset) }
                }
                val music = Xm5Database.getInstance(requireNotNull(context)).musicDao()
                scope.launch { music.save(plays) }
            }
            "history5" -> {
                val headset = boundAddress ?: return
                if (history == null || msg.optString("address") != headset) return
                val rows = msg.optJSONArray("rows") ?: return
                if (rows.length() !in 1..20) return
                val records = (0 until rows.length()).mapNotNull { i ->
                    rows.optJSONObject(i)?.let { pcObservation(it, headset) }
                }
                val dao = Xm5Database.getInstance(requireNotNull(context)).xm5Dao()
                scope.launch { dao.mergeCheckpoints(records) }
            }
            "testNotice", "noticeStatus", "pcAudio", "media", "sceneRun", "sceneMove", "sceneSave" -> features?.invoke(msg)
            "wantPC", "wantPhone" -> {
                val session = linkId
                scope.launch(Dispatchers.Main) {
                    if (session == linkId && negotiated.value)
                        transfer(if (op == "wantPC") ControlHolder.PC else ControlHolder.PHONE)
                }
            }
            "released" -> if (syncState.value.moving) reclaim(true)
            "taken" -> if (syncState.value.moving && yielded) pcReady()
            "failed" -> if (syncState.value.moving && yielded) reclaim(false)
            "restoreFailed" -> {
                if (!syncState.value.moving || !yielded) return
                move?.cancel()
                yielded = false
                pairing?.edit()?.remove("pcHeadset")?.apply()
                phoneState()
                status("恢复失败，请手动重试")
            }
            "pcLost" -> {
                if (yielded && !syncState.value.moving) {
                    cancelCommands()
                    real?.endMirror()
                    pairing?.edit()?.remove("pcHeadset")?.apply()
                    _syncState.update { it.copy(active = false) }
                    if (eligible() || recoveringQuality) reclaim(false) else status("电脑已失去设置连接")
                }
            }
            "done" -> if (yielded) pending[msg.optLong("id", -1)]?.complete(msg.optBoolean("ok"))
            "resync" -> if (!syncState.value.moving && !yielded && real != null) {
                phoneState()
            }
            "frame" -> if (yielded && !syncState.value.moving) msg.toFrame()?.let { real?.mirror(it) }
            "command" -> {
                val cmd = msg.toFrame()?.command() ?: return
                val id = msg.optLong("id", -1)
                val session = linkId
                scope.launch {
                    val ok = real?.applyFromPc(cmd) {
                        session == linkId && bound && boundAddress == address() && !yielded &&
                            !syncState.value.moving && syncState.value.active
                    } == true
                    if (bound && session == linkId) {
                        server?.send(JSONObject().put("op", "done").put("id", id).put("ok", ok))
                    }
                }
            }
            "error" -> status("操作未确认，请检查耳机状态")
        }
    }

    fun requestControlHandoff(target: ControlHolder) {
        if (repository.state.value.operationMode == com.xm5.connect.model.OperationMode.DEMO) {
            applyControlHandoff(target, "request", "demo", false)
            return
        }
        if (bound && negotiated.value) transfer(target)
        else if (!bound && yielded && target == ControlHolder.PHONE && eligible()) {
            clearOfflineOwner()
            connectPhone()
        } else status("请先连接已配对的电脑")
    }

    fun setForwardNotificationsToPc(enabled: Boolean) {
        _syncState.update { it.copy(forwardNotificationsToPc = enabled) }
    }

    fun sendSessionSync(sessionsJson: String) {
        broadcastRaw(LanSyncProtocol.encode(LanSyncProtocol.SyncMessage.SessionSync(
            device = ControlHolder.PHONE, sessionsJsonArray = sessionsJson)))
    }

    // Legacy in-process protocol used by the demo. No LAN traffic is dispatched here.
    fun processIncomingMessage(rawJson: String): Boolean {
        val message = LanSyncProtocol.decode(rawJson) ?: return false
        return when (message) {
            is LanSyncProtocol.SyncMessage.Command -> {
                executeRemoteCommand(message)
                true
            }
            is LanSyncProtocol.SyncMessage.ControlHandoff -> {
                applyControlHandoff(
                    target = message.target,
                    action = "ack",
                    reason = message.reason.ifBlank { "pc_handoff" },
                    notifyClients = true
                )
                true
            }
            is LanSyncProtocol.SyncMessage.SessionSync -> {
                onSessionSyncReceived?.invoke(message.sessionsJsonArray)
                _syncState.update { it.copy(lastSyncMessage = "已接收电脑端聆听会话同步") }
                true
            }
            is LanSyncProtocol.SyncMessage.StateUpdate,
            is LanSyncProtocol.SyncMessage.Notification -> {
                _syncState.update { it.copy(lastSyncMessage = "收到协同消息: ${message.type}") }
                true
            }
        }
    }

    private fun applyControlHandoff(
        target: ControlHolder,
        action: String,
        reason: String,
        notifyClients: Boolean
    ) {
        if (target == ControlHolder.PC) {
            // Release exclusive Android RFCOMM link so Windows PC can attach cleanly
            repository.disconnect()
            _syncState.update {
                it.copy(
                    controlHolder = ControlHolder.PC,
                    lastSyncMessage = "已释放手机控制权，由电脑端接管"
                )
            }
        } else {
            _syncState.update {
                it.copy(
                    controlHolder = ControlHolder.PHONE,
                    lastSyncMessage = "手机端已接管耳机控制权"
                )
            }
            repository.connect()
        }

        if (notifyClients) {
            val handoffMsg = LanSyncProtocol.SyncMessage.ControlHandoff(
                target = target,
                action = action,
                reason = reason
            )
            broadcastRaw(LanSyncProtocol.encode(handoffMsg))
            broadcastCurrentState()
        }
    }

    private fun executeRemoteCommand(cmd: LanSyncProtocol.SyncMessage.Command) {
        val p = cmd.params
        val current = repository.state.value
        when (cmd.action.lowercase()) {
            "request_state" -> {
                broadcastCurrentState()
            }
            "set_ambient_sound", "set_ambient" -> {
                val mode = parseEnum<AmbientSoundMode>(p["mode"] as? String) ?: current.ambientSoundMode
                val level = (p["level"] as? Number)?.toInt() ?: current.ambientSoundLevel
                val focus = p["focusOnVoice"] as? Boolean ?: current.focusOnVoice
                repository.setAmbientSound(mode, level, focus)
            }
            "set_eq_preset" -> {
                val preset = parseEnum<EqPreset>(p["preset"] as? String) ?: return
                repository.setEqPreset(preset)
            }
            "set_custom_eq" -> {
                val bands = (p["bands"] as? List<*>)?.mapNotNull { (it as? Number)?.toInt() }
                    ?: current.eqBands
                val clearBass = (p["clearBass"] as? Number)?.toInt() ?: current.clearBass
                repository.setCustomEq(bands, clearBass)
            }
            "set_dsee" -> {
                val enabled = p["enabled"] as? Boolean ?: return
                repository.setDseeExtreme(enabled)
            }
            "set_speak_to_chat" -> {
                val enabled = p["enabled"] as? Boolean ?: current.speakToChatEnabled
                val sens = parseEnum<SpeakToChatSensitivity>(p["sensitivity"] as? String)
                    ?: current.speakToChatSensitivity
                val dur = parseEnum<SpeakToChatDuration>(p["duration"] as? String)
                    ?: current.speakToChatDuration
                repository.setSpeakToChat(enabled, sens, dur)
            }
            "set_connection_quality" -> {
                val mode = parseEnum<ConnectionQualityMode>(p["mode"] as? String) ?: return
                repository.setConnectionQuality(mode)
            }
            "set_multipoint" -> {
                val enabled = p["enabled"] as? Boolean ?: return
                repository.setMultipointEnabled(enabled)
            }
            "switch_audio_device" -> {
                val mac = p["macAddress"] as? String ?: return
                repository.switchActiveAudioDevice(mac)
            }
            "toggle_playback_lock" -> {
                val mac = p["macAddress"] as? String ?: return
                repository.togglePlaybackLock(mac)
            }
            "power_off" -> {
                repository.powerOff()
            }
        }
        _syncState.update {
            it.copy(lastSyncMessage = "已执行电脑端指令: ${cmd.action}")
        }
    }

    private fun broadcastCurrentState() {
        val stateMsg = LanSyncProtocol.buildStateUpdate(
            state = repository.state.value,
            controlHolder = _syncState.value.controlHolder
        )
        broadcastRaw(LanSyncProtocol.encode(stateMsg))
    }

    private fun broadcastRaw(json: String) {
        if (bound) server?.send(JSONObject(json))
    }

    private inline fun <reified T : Enum<T>> parseEnum(raw: String?): T? {
        if (raw.isNullOrBlank()) return null
        return enumValues<T>().firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) }
    }

    private fun resolveLocalIpv4Address(): String {
        return try {
            val interfaces = Collections.list(NetworkInterface.getNetworkInterfaces())
            val candidates = mutableListOf<Pair<Int, String>>()
            for (nif in interfaces) {
                if (!nif.isUp || nif.isLoopback) continue
                val priority = if (nif.name.startsWith("wlan", ignoreCase = true)) 0 else 1
                for (addr in Collections.list(nif.inetAddresses)) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                        addr.hostAddress?.let { candidates += priority to it }
                    }
                }
            }
            candidates.sortedBy { it.first }.firstOrNull()?.second ?: "127.0.0.1"
        } catch (_: Exception) {
            "127.0.0.1"
        }
    }

}
