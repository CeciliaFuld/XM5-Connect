package com.xm5.connect.bluetooth

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.xm5.connect.model.ConnectionState
import com.xm5.connect.model.LogDirection
import com.xm5.connect.model.PairedBluetoothDevice
import com.xm5.connect.model.ProtocolLogEntry
import com.xm5.connect.protocol.CommandWhitelist
import com.xm5.connect.protocol.DecodeResult
import com.xm5.connect.protocol.V2Command
import com.xm5.connect.protocol.V2Frame
import com.xm5.connect.protocol.V2FrameCodec
import com.xm5.connect.protocol.toHexString
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.min

/**
 * Classic Bluetooth RFCOMM/SPP client for Sony WH-1000XM5 MDR V2 protocol.
 *
 * Key guarantees:
 * 1. Dynamic SDP UUID discovery prioritizing any UUID starting with `956c7b26-`,
 *    falling back to verified Sony V2 UUIDs (`956c7b26-d49a-4ba8-b03f-b17d393cb6e2`
 *    and `956c7b26-d49a-4ba8-b03b-b179e64cd11a`).
 * 2. Every outbound command passes through [CommandWhitelist.validateOutbound] before
 *    encoding or writing; blocked commands are never transmitted and are logged as BLOCKED.
 * 3. Stop-and-Wait 1-bit sequence number ARQ handshake with ACK timeout & retry.
 * 4. Safe Android 12+ (`BLUETOOTH_CONNECT`) permission checks — never throws unhandled
 *    [SecurityException] on realme GT6 / Android 14-16.
 * 5. Exponential backoff automatic reconnection on unexpected RFCOMM disconnects.
 */
class RfcommTransport(
    private val context: Context,
    private val externalScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
) {

    companion object {
        const val SONY_V2_UUID_PREFIX = "956c7b26-"

        // Primary WH-1000XM5 V2 RFCOMM UUID (confirmed across Gadgetbridge, libmdr, omarchy-sony-xm5)
        val SONY_V2_UUID_PRIMARY: UUID = UUID.fromString("956c7b26-d49a-4ba8-b03f-b17d393cb6e2")

        // Secondary V2 UUID fallback
        val SONY_V2_UUID_FALLBACK: UUID = UUID.fromString("956c7b26-d49a-4ba8-b03b-b179e64cd11a")

        private const val POST_CONNECT_DELAY_MS = 140L
        private const val ACK_TIMEOUT_MS = 1200L
        private const val MAX_SEND_ATTEMPTS = 3
        internal fun retryDelayAfter(failures: Int): Long? =
            if (failures in 1..4) 1000L shl (failures - 1) else null
        private const val MAX_LOG_ENTRIES = 250
    }

    // A second controller can displace us just after a successful handshake.
    // Count those short sessions against the same budget as failed dials.
    internal class ReconnectBackoff(private var singleAttempt: Boolean) {
        private var failures = 0

        fun afterLoss(connectedMs: Long): Long? {
            if (connectedMs >= 15_000L) {
                failures = 0
                singleAttempt = false
                return 0L // First loss of a stable link warrants one immediate retry.
            }
            if (singleAttempt) return null
            failures++
            return retryDelayAfter(failures)
        }
    }

    private val _connectionState = MutableStateFlow<ConnectionState>(ConnectionState.DISCONNECTED)
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _pairedDevices = MutableStateFlow<List<PairedBluetoothDevice>>(emptyList())
    val pairedDevices: StateFlow<List<PairedBluetoothDevice>> = _pairedDevices.asStateFlow()

    private val _protocolLogs = MutableStateFlow<List<ProtocolLogEntry>>(emptyList())
    val protocolLogs: StateFlow<List<ProtocolLogEntry>> = _protocolLogs.asStateFlow()

    private val _inboundFrames = MutableSharedFlow<V2Frame>(extraBufferCapacity = 64)
    val inboundFrames: SharedFlow<V2Frame> = _inboundFrames.asSharedFlow()

    private val logIdCounter = AtomicLong(1L)
    private val sendMutex = Mutex()
    private val rawWriteMutex = Mutex()
    private val ackLock = Any()

    @Volatile
    private var socket: BluetoothSocket? = null

    @Volatile
    private var outputStream: OutputStream? = null

    @Volatile
    private var pendingSocket: BluetoothSocket? = null

    @Volatile
    private var activeAddress: String? = null

    @Volatile
    private var userRequestedDisconnect = false

    @Volatile
    private var outboundSeq: Byte = 0

    @Volatile
    private var expectedAckSeq: Byte = -1

    @Volatile
    private var pendingAck: CompletableDeferred<Boolean>? = null

    private var connectionJob: Job? = null
    private var lastSuccessfulUuid: UUID? = null
    private var readerJob: Job? = null
    private var onConnectedCallback: (suspend () -> Boolean)? = null

    fun setOnConnectedCallback(callback: suspend () -> Boolean) {
        onConnectedCallback = callback
    }

    fun hasBluetoothConnectPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.BLUETOOTH_CONNECT
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    private fun getBluetoothAdapter(): BluetoothAdapter? {
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        return manager?.adapter
    }

    @SuppressLint("MissingPermission")
    fun refreshPairedDevices(): List<PairedBluetoothDevice> {
        if (!hasBluetoothConnectPermission()) {
            log(
                direction = LogDirection.ERROR,
                frameType = "BT",
                commandName = "PERMISSION_DENIED",
                rawHex = "",
                summary = "Missing BLUETOOTH_CONNECT permission (Android 12+)"
            )
            _connectionState.value = ConnectionState.ERROR(
                "需要授予「附近设备」(BLUETOOTH_CONNECT) 权限以读取已配对耳机"
            )
            _pairedDevices.value = emptyList()
            return emptyList()
        }

        val adapter = getBluetoothAdapter()
        if (adapter == null) {
            _connectionState.value = ConnectionState.ERROR("当前设备不支持经典蓝牙")
            _pairedDevices.value = emptyList()
            return emptyList()
        }

        if (!adapter.isEnabled) {
            _connectionState.value = ConnectionState.ERROR("蓝牙未开启，请先打开手机蓝牙")
            _pairedDevices.value = emptyList()
            return emptyList()
        }

        return try {
            val bonded = adapter.bondedDevices.orEmpty()
                .map { device ->
                    val name = device.name?.takeIf { it.isNotBlank() } ?: device.address
                    val lower = name.lowercase()
                    val hasSonyUuid = device.uuids?.any {
                        it.uuid.toString().lowercase().startsWith(SONY_V2_UUID_PREFIX)
                    } == true
                    val isLikelyXm5 = lower.contains("wh-1000xm5") ||
                        lower.contains("xm5") ||
                        hasSonyUuid
                    PairedBluetoothDevice(
                        name = name,
                        address = device.address,
                        isLikelyXm5 = isLikelyXm5
                    )
                }
                .sortedWith(compareByDescending<PairedBluetoothDevice> { it.isLikelyXm5 }.thenBy { it.name })

            _pairedDevices.value = bonded
            log(
                direction = LogDirection.INFO,
                frameType = "BT",
                commandName = "SCAN_BONDED",
                rawHex = "",
                summary = "Found ${bonded.size} paired devices (${bonded.count { it.isLikelyXm5 }} likely XM5)"
            )
            bonded
        } catch (se: SecurityException) {
            _connectionState.value = ConnectionState.ERROR("蓝牙权限校验失败：${se.message ?: "SecurityException"}")
            log(LogDirection.ERROR, "BT", "SECURITY_EXCEPTION", "", se.message ?: "SecurityException")
            emptyList()
        }
    }

    fun connect(address: String? = null, singleAttempt: Boolean = false) {
        userRequestedDisconnect = false
        val previousJob = connectionJob
        previousJob?.cancel()
        closeSocketInternal()
        connectionJob = externalScope.launch {
            previousJob?.cancelAndJoin()
            closeSocketInternal()

            if (!hasBluetoothConnectPermission()) {
                _connectionState.value = ConnectionState.ERROR(
                    "请先在系统弹窗或设置中授予「附近设备」(BLUETOOTH_CONNECT) 权限"
                )
                return@launch
            }

            val adapter = getBluetoothAdapter()
            if (adapter == null || !adapter.isEnabled) {
                _connectionState.value = ConnectionState.ERROR("蓝牙不可用或未开启")
                return@launch
            }

            _connectionState.value = ConnectionState.SCANNING
            val bonded = refreshPairedDevices()
            val targetAddress = address
                ?: bonded.firstOrNull { it.isLikelyXm5 }?.address
                ?: bonded.firstOrNull()?.address

            if (targetAddress == null) {
                _connectionState.value = ConnectionState.ERROR("未找到已配对的 WH-1000XM5，请先在系统蓝牙中配对")
                return@launch
            }

            activeAddress = targetAddress
            connectWithBackoff(adapter, targetAddress, singleAttempt)
        }
    }

    fun disconnect(userInitiated: Boolean = true) {
        userRequestedDisconnect = userInitiated
        connectionJob?.cancel()
        closeSocketInternal()
        _connectionState.value = ConnectionState.DISCONNECTED
        log(LogDirection.INFO, "RFCOMM", "DISCONNECT", "", "Disconnected by user")
    }

    private suspend fun connectWithBackoff(adapter: BluetoothAdapter, address: String, singleAttempt: Boolean) {
        val retries = ReconnectBackoff(singleAttempt)

        while (kotlinx.coroutines.currentCoroutineContext().isActive && !userRequestedDisconnect) {
            var connectedMs = 0L
            _connectionState.value = ConnectionState.CONNECTING
            val connected = openRfcommSocket(adapter, address)
            if (connected) {
                outboundSeq = 0
                val currentSocket = socket ?: break
                val reader = launchReaderLoop(currentSocket)
                try {
                    delay(POST_CONNECT_DELAY_MS)
                    if (onConnectedCallback?.invoke() == true && reader.isActive && !userRequestedDisconnect) {
                        val connectedAt = SystemClock.elapsedRealtime()
                        _connectionState.value = ConnectionState.CONNECTED
                        log(LogDirection.INFO, "RFCOMM", "CONNECTED", "", "XM5 handshake complete")
                        reader.join()
                        if (userRequestedDisconnect) return
                        connectedMs = SystemClock.elapsedRealtime() - connectedAt
                        _connectionState.value = ConnectionState.CONNECTING
                    }
                } finally {
                    closeSocketInternal()
                    withContext(kotlinx.coroutines.NonCancellable) { reader.cancelAndJoin() }
                }
            }
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            if (userRequestedDisconnect) return
            val backoffMs = retries.afterLoss(connectedMs)
            if (backoffMs == null) {
                _connectionState.value = ConnectionState.ERROR(
                    "耳机控制未连接。若电脑已直连，请让两端接入同一局域网并开启电脑协同，或先在电脑断开控制。也请检查耳机电源并关闭 Sony Sound Connect。"
                )
                return
            }
            log(LogDirection.INFO, "RFCOMM", "RECONNECT_WAIT", "",
                "Control link lasted ${connectedMs}ms; retrying in ${backoffMs}ms")
            delay(backoffMs)
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun openRfcommSocket(adapter: BluetoothAdapter, address: String): Boolean =
        withContext(Dispatchers.IO) {
            if (!hasBluetoothConnectPermission()) return@withContext false
            val device: BluetoothDevice = try {
                adapter.getRemoteDevice(address)
            } catch (e: IllegalArgumentException) {
                log(LogDirection.ERROR, "BT", "BAD_ADDRESS", "", "Invalid MAC address: $address")
                return@withContext false
            }

            val candidateUuids = discoverCandidateUuids(device)
            log(
                LogDirection.INFO,
                "SDP",
                "UUID_DISCOVERY",
                "",
                "Trying V2 UUIDs: ${candidateUuids.joinToString { it.toString() }}"
            )

            for (uuid in candidateUuids) {
                if (!isActive || userRequestedDisconnect) return@withContext false
                val tried = tryConnectUuid(device, uuid, secure = true)
                    ?: tryConnectUuid(device, uuid, secure = false)
                if (tried != null) {
                    socket = tried
                    if (!isActive || userRequestedDisconnect) {
                        closeSocketInternal()
                        return@withContext false
                    }
                    outputStream = try {
                        tried.outputStream
                    } catch (_: IOException) {
                        closeSocketInternal()
                        continue
                    }
                    lastSuccessfulUuid = uuid
                    log(LogDirection.INFO, "SDP", "UUID_SELECTED", "", "Connected via RFCOMM UUID $uuid")
                    return@withContext true
                }
            }
            false
        }

    @SuppressLint("MissingPermission")
    private fun discoverCandidateUuids(device: BluetoothDevice): List<UUID> {
        val ordered = linkedSetOf<UUID>()
        lastSuccessfulUuid?.let { ordered.add(it) }
        try {
            val discovered = device.uuids.orEmpty()
                .map { it.uuid }
                .filter { it.toString().lowercase().startsWith(SONY_V2_UUID_PREFIX) }
            ordered.addAll(discovered)
        } catch (_: SecurityException) {
            // Fall through to standard Sony V2 UUIDs
        }
        ordered.add(SONY_V2_UUID_PRIMARY)
        ordered.add(SONY_V2_UUID_FALLBACK)
        return ordered.toList()
    }

    @SuppressLint("MissingPermission")
    private suspend fun tryConnectUuid(device: BluetoothDevice, uuid: UUID, secure: Boolean): BluetoothSocket? {
        var candidate: BluetoothSocket? = null
        return try {
            candidate = if (secure) {
                device.createRfcommSocketToServiceRecord(uuid)
            } else {
                device.createInsecureRfcommSocketToServiceRecord(uuid)
            }
            pendingSocket = candidate
            if (!kotlinx.coroutines.currentCoroutineContext().isActive || userRequestedDisconnect) {
                candidate.close()
                return null
            }
            // BluetoothSocket.connect blocks even after coroutine cancellation.
            val socketToOpen = candidate
            val deadline = externalScope.launch(Dispatchers.IO) {
                delay(4000)
                if (pendingSocket === socketToOpen && !socketToOpen.isConnected)
                    runCatching { socketToOpen.close() }
            }
            try {
                socketToOpen.connect()
                socketToOpen
            } finally {
                deadline.cancel()
            }
        } catch (se: SecurityException) {
            log(LogDirection.ERROR, "RFCOMM", "SECURITY_EXCEPTION", "", se.message ?: "Permission denied")
            try { candidate?.close() } catch (_: IOException) {}
            null
        } catch (ioe: IOException) {
            try { candidate?.close() } catch (_: IOException) {}
            null
        } finally {
            pendingSocket = null
        }
    }

    private fun launchReaderLoop(btSocket: BluetoothSocket): Job {
        val job = externalScope.launch(Dispatchers.IO) {
            val input: InputStream = try {
                btSocket.inputStream
            } catch (e: IOException) {
                return@launch
            }
            val decoder = V2FrameCodec.StreamDecoder()
            val buffer = ByteArray(1024)
            while (isActive && btSocket.isConnected) {
                val readCount = try {
                    input.read(buffer)
                } catch (e: IOException) {
                    if (!userRequestedDisconnect) {
                        log(LogDirection.ERROR, "RFCOMM", "READ_EOF", "", e.message ?: "Socket closed")
                    }
                    break
                }
                if (readCount <= 0) break

                val decoded = decoder.feed(buffer, readCount)
                for (result in decoded) {
                    when (result) {
                        is DecodeResult.Success -> handleInboundFrame(result.frame)
                        is DecodeResult.Error -> {
                            log(LogDirection.ERROR, "V2", "FRAME_DECODE_ERR", "", result.reason)
                        }
                    }
                }
            }
        }
        readerJob = job
        return job
    }

    private suspend fun handleInboundFrame(frame: V2Frame) {
        val wireHex = V2FrameCodec.encode(frame).toHexString()
        if (frame.dataType == V2FrameCodec.DATA_TYPE_ACK) {
            var matched = false
            synchronized(ackLock) {
                if (pendingAck != null && frame.seqNum == expectedAckSeq) {
                    outboundSeq = frame.seqNum
                    pendingAck?.complete(true)
                    pendingAck = null
                    expectedAckSeq = -1
                    matched = true
                }
            }
            log(
                direction = LogDirection.RX,
                frameType = V2FrameCodec.dataTypeLabel(frame.dataType),
                commandName = if (matched) "ACK" else "ACK_DUP",
                rawHex = wireHex,
                summary = "Received ACK seq=${frame.seqNum.toInt() and 0x01}"
            )
            return
        }

        // Send immediate Stop-and-Wait ACK (seq = 1 - frame.seqNum) for any inbound data packet
        sendAckFrame(frame.seqNum)

        log(
            direction = LogDirection.RX,
            frameType = V2FrameCodec.dataTypeLabel(frame.dataType),
            commandName = "INBOUND_0x${frame.payload.firstOrNull()?.let { "%02X".format(it.toInt() and 0xFF) } ?: "00"}",
            rawHex = wireHex,
            summary = "Received ${frame.payload.size}B payload (seq=${frame.seqNum.toInt() and 0x01})"
        )
        _inboundFrames.emit(frame)
    }

    private suspend fun sendAckFrame(receivedSeq: Byte) {
        val ack = V2FrameCodec.buildAck(receivedSeq)
        val wire = V2FrameCodec.encode(ack)
        rawWriteMutex.withLock {
            try {
                outputStream?.apply {
                    write(wire)
                    flush()
                }
            } catch (ioe: IOException) {
                log(LogDirection.ERROR, "RFCOMM", "ACK_TX_FAIL", wire.toHexString(), ioe.message ?: "Write error")
            }
        }
    }

    /**
     * Validates [command] against [CommandWhitelist], then transmits it over RFCOMM using
     * Sony V2 Stop-and-Wait 1-bit SEQ ACK handshake with retries.
     */
    suspend fun sendCommand(command: V2Command): Boolean {
        // Mandatory safety gate: validate every outbound payload BEFORE encoding/sending
        val verdict = CommandWhitelist.validateOutbound(command.dataType, command.payload)
        when (verdict) {
            is CommandWhitelist.WhitelistResult.Blocked -> {
                log(
                    direction = LogDirection.BLOCKED,
                    frameType = V2FrameCodec.dataTypeLabel(command.dataType),
                    commandName = verdict.commandName,
                    rawHex = command.payload.toHexString(),
                    summary = "BLOCKED by CommandWhitelist: ${verdict.reason}",
                    blockedByWhitelist = true
                )
                return false
            }
            is CommandWhitelist.WhitelistResult.Allowed -> {
                // Allowed; proceed to Stop-and-Wait transmit
            }
        }

        return sendMutex.withLock {
            val out = outputStream
            if (out == null || socket?.isConnected != true) {
                log(
                    direction = LogDirection.ERROR,
                    frameType = V2FrameCodec.dataTypeLabel(command.dataType),
                    commandName = command.name,
                    rawHex = command.payload.toHexString(),
                    summary = "Cannot send ${command.name}: RFCOMM not connected"
                )
                return@withLock false
            }

            // On a lost ACK a write may already have taken effect. A fresh socket
            // resets Sony's one-bit sequence number before the next operation.
            val attempts = if ("_GET_" in verdict.commandName || verdict.commandName.endsWith("_GET"))
                MAX_SEND_ATTEMPTS else 1
            val channel = socket
            repeat(attempts) { attemptIdx ->
                if (channel !== socket || out !== outputStream) return@withLock false
                val seq = outboundSeq
                val expectedAck = V2FrameCodec.nextSeq(seq)
                val frame = V2Frame(command.dataType, seq, command.payload)
                val wire = V2FrameCodec.encode(frame)

                val ackDeferred = CompletableDeferred<Boolean>()
                synchronized(ackLock) {
                    expectedAckSeq = expectedAck
                    pendingAck = ackDeferred
                }

                val wrote = rawWriteMutex.withLock {
                    try {
                        out.write(wire)
                        out.flush()
                        true
                    } catch (ioe: IOException) {
                        log(LogDirection.ERROR, "RFCOMM", "TX_FAIL", wire.toHexString(), ioe.message ?: "Write failed")
                        false
                    }
                }
                if (!wrote) {
                    synchronized(ackLock) {
                        pendingAck = null
                        expectedAckSeq = -1
                    }
                    runCatching { channel?.close() }
                    return@withLock false
                }

                log(
                    direction = LogDirection.TX,
                    frameType = V2FrameCodec.dataTypeLabel(command.dataType),
                    commandName = command.name,
                    rawHex = wire.toHexString(),
                    summary = if (attemptIdx == 0) command.summary else "${command.summary} (retry #$attemptIdx)"
                )

                val acked = withTimeoutOrNull(ACK_TIMEOUT_MS) { ackDeferred.await() } == true
                if (acked) {
                    return@withLock true
                }

                synchronized(ackLock) {
                    pendingAck = null
                    expectedAckSeq = -1
                }
            }

            log(
                direction = LogDirection.ERROR,
                frameType = V2FrameCodec.dataTypeLabel(command.dataType),
                commandName = command.name,
                rawHex = command.payload.toHexString(),
                summary = "ACK timeout after $attempts attempts for ${command.name}"
            )
            runCatching { channel?.close() }
            false
        }
    }

    fun clearLogs() {
        _protocolLogs.value = emptyList()
    }

    internal fun log(
        direction: LogDirection,
        frameType: String,
        commandName: String,
        rawHex: String,
        summary: String,
        blockedByWhitelist: Boolean = false
    ) {
        val entry = ProtocolLogEntry(
            id = logIdCounter.getAndIncrement(),
            timestampMs = System.currentTimeMillis(),
            direction = direction,
            frameType = frameType,
            commandName = commandName,
            rawHex = rawHex,
            summary = summary,
            blockedByWhitelist = blockedByWhitelist
        )
        val updated = (_protocolLogs.value + entry).takeLast(MAX_LOG_ENTRIES)
        _protocolLogs.value = updated
    }

    private fun closeSocketInternal() {
        try {
            pendingSocket?.close()
        } catch (e: IOException) {
            android.util.Log.w("XM5", "Closing pending connection failed", e)
        }
        synchronized(ackLock) {
            pendingAck?.complete(false)
            pendingAck = null
            expectedAckSeq = -1
        }
        try {
            outputStream?.close()
        } catch (_: IOException) {
        }
        outputStream = null
        try {
            socket?.close()
        } catch (_: IOException) {
        }
        socket = null
    }
}
