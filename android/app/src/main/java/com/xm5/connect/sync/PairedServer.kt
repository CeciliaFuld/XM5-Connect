package com.xm5.connect.sync

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.java_websocket.WebSocket
import org.java_websocket.handshake.ClientHandshake
import org.java_websocket.server.DefaultSSLWebSocketServerFactory
import org.java_websocket.server.WebSocketServer
import org.json.JSONException
import org.json.JSONObject
import java.net.InetSocketAddress
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import kotlin.concurrent.schedule
import java.util.Timer

/** One explicitly approved LAN peer. Discovery and QR carry no credentials. */
internal class PairedServer(
    context: Context, port: Int,
    private val status: (String, String?) -> Unit,
    private val receive: (JSONObject) -> Unit,
    private val offline: () -> Unit,
) : WebSocketServer(InetSocketAddress(port), 2), NsdManager.RegistrationListener {
    private val prefs = context.getSharedPreferences("xm5_lan_pair", Context.MODE_PRIVATE)
    private val nsd = context.getSystemService(NsdManager::class.java)
    private val timer = Timer("xm5-pair", true)
    private var registered = false
    private var stopped = false
    private var candidate: WebSocket? = null
    private var pending = ""
    private var phoneOk = false
    private var pcOk = false
    @Volatile private var peer: WebSocket? = null
    private val cert: ByteArray

    init {
        val alias = "XM5ConnectLanTls"
        val android = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (!android.containsAlias(alias)) {
            val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
                .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256)
                .build()
            KeyPairGenerator.getInstance("EC", "AndroidKeyStore").apply {
                initialize(spec)
                generateKeyPair()
            }
        }
        val identity = android.getCertificate(alias) as X509Certificate
        cert = identity.encoded
        val manager = object : javax.net.ssl.X509ExtendedKeyManager() {
            override fun chooseEngineServerAlias(type: String, issuers: Array<out java.security.Principal>?, engine: javax.net.ssl.SSLEngine?) =
                alias.takeIf { type == "EC" }
            override fun chooseServerAlias(type: String, issuers: Array<out java.security.Principal>?, socket: java.net.Socket?) =
                alias.takeIf { type == "EC" }
            override fun getPrivateKey(name: String) = android.getKey(alias, null) as java.security.PrivateKey
            override fun getCertificateChain(name: String) = arrayOf(identity)
            override fun getServerAliases(type: String, issuers: Array<out java.security.Principal>?) =
                arrayOf(alias).takeIf { type == "EC" }
            override fun getClientAliases(type: String, issuers: Array<out java.security.Principal>?) = null
            override fun chooseClientAlias(types: Array<out String>?, issuers: Array<out java.security.Principal>?, socket: java.net.Socket?) = null
        }
        val tls = SSLContext.getInstance("TLS").apply { init(arrayOf(manager), null, SecureRandom()) }
        setWebSocketFactory(DefaultSSLWebSocketServerFactory(tls))
        isReuseAddr = true
        isTcpNoDelay = true
        connectionLostTimeout = 6
    }

    override fun onOpen(conn: WebSocket, handshake: ClientHandshake) {
        if (!conn.remoteSocketAddress.address.isSiteLocalAddress || handshake.resourceDescriptor != "/xm5" || !conn.hasSSLSupport() ||
            handshake.hasFieldValue("Origin")) {
            conn.close(1008, "Only the desktop app can connect")
            return
        }
        timer.schedule(90000) { if (conn !== peer && conn.isOpen) conn.close(1008, "Pairing expired") }
    }

    @Synchronized override fun onMessage(conn: WebSocket, message: String) {
        if (stopped || message.length > 16384) {
            conn.close(1009)
            return
        }
        try {
            val packet = JSONObject(message)
            val op = packet.getString("op")
            if (conn === peer) {
                if (op == "forget") forget() else receive(packet)
                return
            }
            if (op == "confirm" && conn === candidate) {
                pcOk = true
                approve()
                return
            }
            val token = packet.optString("token")
            if (op != "hello" || !conn.isOpen || !token.matches(Regex("[0-9a-f]{64}")) || candidate != null) {
                conn.close(1008, "Pairing refused")
                return
            }
            val digest = MessageDigest.getInstance("SHA-256")
            val hash = Base64.encodeToString(digest.digest(token.toByteArray()), Base64.NO_WRAP)
            val saved = prefs.getString("peer", null)
            // Keep the old authorization until both people confirm a replacement.
            val trusted = saved != null && saved == hash
            val previous = peer
            if (previous != null) {
                // A Wi-Fi change can leave the old TCP connection half-open.
                // Only the already paired computer may replace that session.
                if (!trusted) {
                    conn.close(1008, "Pairing refused")
                    return
                }
                peer = null
                offline()
                previous.close(1001, "Session replaced")
                android.util.Log.i("XM5Link", "paired session resumed")
            }
            if (saved != null && !trusted && !packet.optBoolean("repair")) {
                conn.close(1008, "Forget the previous computer first")
                return
            }
            candidate = conn
            pending = hash
            phoneOk = trusted
            pcOk = trusted
            if (trusted) approve() else {
                val code = digest.digest(cert + token.toByteArray()).take(6)
                    .joinToString("") { "%02X".format(it) }.chunked(4).joinToString(" ")
                status(if (saved == null) "请核对电脑显示的配对码" else "确认后将替换原电脑授权，请核对配对码", code)
                conn.send("""{"op":"confirm"}""")
            }
        } catch (e: JSONException) {
            conn.close(1008, "Invalid packet")
        }
    }

    @Synchronized fun confirm(accept: Boolean) {
        if (!accept) {
            candidate?.close(1008, "Cancelled")
            candidate = null
            status("已取消配对", null)
            return
        }
        phoneOk = true
        approve()
    }

    private fun approve() {
        val conn = candidate ?: return
        if (!pcOk || !phoneOk || !conn.isOpen) return
        if (prefs.getString("peer", null) != pending &&
            !prefs.edit().putString("peer", pending).commit()) {
            status("无法保存电脑授权，请检查存储空间", null)
            conn.close(1011, "Authorization was not saved")
            return
        }
        peer = conn
        candidate = null
        status("已授权电脑", null)
        conn.send("""{"op":"ready","stateChecks":true}""")
    }

    @Synchronized fun forget() {
        prefs.edit().remove("peer").remove("pcHeadset").apply()
        candidate?.close(1008)
        candidate = null
        peer?.let {
            if (it.isOpen) it.send("""{"op":"forgotten"}""")
            it.close(1000)
            peer = null
            offline()
        }
        status("已解除配对", null)
    }

    fun send(packet: JSONObject): Boolean {
        val conn = peer ?: return false
        if (!conn.isOpen) return false
        return try {
            conn.send(packet.toString())
            true
        } catch (e: org.java_websocket.exceptions.WebsocketNotConnectedException) {
            status("协同连接已断开", null)
            false
        }
    }

    @Synchronized override fun onClose(conn: WebSocket, code: Int, reason: String, remote: Boolean) {
        if (conn === candidate) {
            candidate = null
            status("配对已取消或超时", null)
        }
        if (conn === peer) {
            peer = null
            offline()
        }
    }

    override fun onError(conn: WebSocket?, ex: Exception) {
        android.util.Log.w("XM5Sync", "WebSocket failure", ex)
        if (conn == null || conn === peer) status("连接异常 · " + ex.javaClass.simpleName, null)
    }

    @Synchronized override fun onStart() {
        if (stopped) return
        nsd.registerService(NsdServiceInfo().apply {
            serviceName = "XM5 Connect"
            serviceType = "_xm5sync._tcp."
            port = this@PairedServer.port
        }, NsdManager.PROTOCOL_DNS_SD, this)
        status("等待电脑连接", null)
    }

    @Synchronized override fun onServiceRegistered(info: NsdServiceInfo) {
        registered = true
        if (stopped) nsd.unregisterService(this)
    }
    override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
    override fun onRegistrationFailed(info: NsdServiceInfo, code: Int) = status("自动发现失败，可手填地址 · $code", null)
    override fun onUnregistrationFailed(info: NsdServiceInfo, code: Int) {
        android.util.Log.w("XM5Sync", "NSD unregister failed $code")
    }
    @Synchronized fun networkLost() {
        // There is no longer a route to send a normal WebSocket close frame.
        // Free this peer immediately so an authenticated reconnect can succeed.
        peer?.let {
            peer = null
            offline()
            it.closeConnection(1001, "Network changed")
        }
    }

    fun disconnectPeer() {
        peer?.close(1001, "Recheck control owner")
    }

    fun shutdown() {
        synchronized(this) {
            stopped = true
            timer.cancel()
            if (registered) nsd.unregisterService(this)
        }
        stop(1000)
    }
}
