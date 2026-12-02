/*
 *    Copyright 2022-2024 mkckr0
 *
 *    Licensed under the Apache License, Version 2.0 (the "License");
 *    you may not use this file except in compliance with the License.
 *    You may obtain a copy of the License at
 *
 *        http://www.apache.org/licenses/LICENSE-2.0
 *
 *    Unless required by applicable law or agreed to in writing, software
 *    distributed under the License is distributed on an "AS IS" BASIS,
 *    WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *    See the License for the specific language governing permissions and
 *    limitations under the License.
 */

package io.github.mkckr0.audio_share_app.service

import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.datastore.preferences.core.stringPreferencesKey
import io.github.mkckr0.audio_share_app.R
import io.github.mkckr0.audio_share_app.model.AppSettingsKeys
import io.github.mkckr0.audio_share_app.model.SendSource
import io.github.mkckr0.audio_share_app.model.appSettingsDataStore
import io.github.mkckr0.audio_share_app.pb.Client
import io.ktor.network.selector.SelectorManager
import io.ktor.network.sockets.ServerSocket
import io.ktor.network.sockets.Socket
import io.ktor.network.sockets.aSocket
import io.ktor.network.sockets.openReadChannel
import io.ktor.network.sockets.openWriteChannel
import io.ktor.network.sockets.toJavaAddress
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.math.min

/**
 * Owns the peer sessions for the whole app.
 *
 * Two independent legs can run at the same time toward different endpoints:
 * - listen leg: TCP accept loop, one session per peer, downlink fan-out.
 * - connect leg: one dialer session with exponential backoff reconnect.
 *
 * Directions stay leg-exclusive: the listener captures and fans audio out but
 * never plays, the dialer (receiver) plays but never captures. This keeps the
 * microphone from being echoed back through the local speaker while still
 * allowing both roles toward different peers at once.
 */
object SessionManager {

    private val tag: String = SessionManager::class.simpleName ?: "SessionManager"

    const val MODE_CONNECT = "connect"
    const val MODE_LISTEN = "listen"

    data class Config(
        val mode: String,
        val host: String, // connect mode: peer host
        val port: Int,    // connect mode: peer port; listen mode: local port
        val sendEnabled: Boolean,
    )

    interface Callback {
        suspend fun onStatus(message: String)
        suspend fun onPlaybackFormat(format: Client.AudioFormat)
        suspend fun onPlaybackStarted()
        suspend fun onPlaybackStopped()
        suspend fun onAudioData(data: ByteBuffer)
    }

    /** One role instance: own scope, sockets and session list. */
    private class Leg(var cfg: Config) {
        val scope = CoroutineScope(
            SupervisorJob() + Dispatchers.IO + CoroutineName("Session-${cfg.mode}") +
                CoroutineExceptionHandler { _, cause ->
                    Log.d(tag, cause.stackTraceToString())
                }
        )
        val selector = SelectorManager(Dispatchers.IO)
        val sessions = CopyOnWriteArrayList<PeerSession>()

        @Volatile
        var running = false
        var serverSocket: ServerSocket? = null
        var udp: DatagramSocket? = null
        var udpThread: Thread? = null
    }

    private var listenLeg: Leg? = null
    private var connectLeg: Leg? = null

    // Observable leg state for the Compose pages.
    var listenRunning by mutableStateOf(false)
        private set
    var connectRunning by mutableStateOf(false)
        private set

    val isRunning: Boolean get() = listenLeg != null || connectLeg != null

    @Volatile
    var captureActive = false
        private set

    private var appContext: Context? = null

    @Volatile
    private var callback: Callback? = null

    /** Status-only fallback so a leg started outside the media session still reports. */
    private val statusCallback = object : Callback {
        override suspend fun onStatus(message: String) {
            AudioPlayer.message = message
        }

        override suspend fun onPlaybackFormat(format: Client.AudioFormat) {}
        override suspend fun onPlaybackStarted() {}
        override suspend fun onPlaybackStopped() {}
        override suspend fun onAudioData(data: ByteBuffer) {}
    }

    // UI marshalling that survives individual leg cancellation.
    private val mainScope = MainScope()

    private val nextRecvId = AtomicInteger(1)

    @Volatile
    private var playbackOwner: PeerSession? = null

    private val sendLock = Any()
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    // Single thread keeps PCM callbacks ordered and the prebuffer state safe.
    @OptIn(ExperimentalCoroutinesApi::class)
    private val audioDispatcher = Dispatchers.IO.limitedParallelism(1)

    val sessionCount: Int
        get() = (listenLeg?.sessions?.size ?: 0) + (connectLeg?.sessions?.size ?: 0)

    fun start(context: Context, config: Config, callback: Callback? = null) {
        startLeg(context, config, callback)
    }

    fun startListen(context: Context, config: Config, callback: Callback? = null) {
        startLeg(context, config.copy(mode = MODE_LISTEN), callback)
    }

    fun startConnect(context: Context, config: Config, callback: Callback? = null) {
        startLeg(context, config.copy(mode = MODE_CONNECT, sendEnabled = false), callback)
    }

    private fun startLeg(context: Context, config: Config, cb: Callback?) {
        stopLeg(config.mode) // restart only this leg
        Log.d(tag, "start mode=${config.mode} host=${config.host} port=${config.port} send=${config.sendEnabled}")

        val ctx = context.applicationContext
        appContext = ctx
        callback = cb ?: callback ?: statusCallback

        val leg = Leg(config)
        try {
            leg.udp = if (config.mode == MODE_LISTEN) {
                DatagramSocket(config.port)
            } else {
                DatagramSocket()
            }
        } catch (e: Exception) {
            Log.d(tag, "bind udp failed: ${e.message}")
            statusMessage("bind udp :${config.port} failed: ${e.message}")
            leg.scope.cancel()
            leg.selector.close()
            return
        }

        if (listenLeg == null && connectLeg == null) {
            acquireLocks(ctx)
        }
        leg.running = true
        if (config.mode == MODE_LISTEN) {
            listenLeg = leg
            listenRunning = true
        } else {
            connectLeg = leg
            connectRunning = true
        }
        leg.udpThread = thread(name = "SessionUdpRecv-${config.mode}") { udpRecvLoop(leg) }

        if (config.mode == MODE_LISTEN) {
            leg.scope.launch { listenLoop(leg) }
            maybeAutoStartCapture(ctx, config)
        } else {
            leg.scope.launch { dialLoop(leg) }
        }
        status()
    }

    fun stopListen() {
        stopLeg(MODE_LISTEN)
    }

    fun stopConnect() {
        stopLeg(MODE_CONNECT)
    }

    fun stop() {
        stopLeg(MODE_LISTEN)
        stopLeg(MODE_CONNECT)
    }

    private fun stopLeg(mode: String) {
        val leg = if (mode == MODE_LISTEN) listenLeg else connectLeg
        if (mode == MODE_LISTEN) {
            listenLeg = null
            listenRunning = false
        } else {
            connectLeg = null
            connectRunning = false
        }
        if (leg == null) {
            return
        }
        Log.d(tag, "stop $mode")
        leg.running = false
        leg.scope.cancel()
        try {
            leg.serverSocket?.close()
        } catch (_: Exception) {
        }
        leg.serverSocket = null
        leg.selector.close()
        try {
            leg.udp?.close()
        } catch (_: Exception) {
        }
        leg.udp = null
        leg.udpThread?.join(500)
        leg.udpThread = null
        leg.sessions.forEach { it.closeTcp() }
        leg.sessions.clear()
        if (playbackOwner?.leg === leg) {
            playbackOwner = null
            mainScope.launch {
                try {
                    callback?.onPlaybackStopped()
                } catch (_: Exception) {
                }
            }
        }
        if (listenLeg == null && connectLeg == null) {
            releaseLocks()
        }
        status()
    }

    /**
     * Called by CaptureService when the microphone / internal capture starts
     * or stops. Turning capture on re-handshakes the listen leg so the peer
     * asks for our audio again; turning it off stops the outbound streams in
     * place. The connect leg is never touched.
     */
    fun setCaptureActive(active: Boolean) {
        captureActive = active
        val leg = listenLeg ?: return
        val cfg = leg.cfg
        if (active) {
            val hasUplink = leg.sessions.any { it.sendId != 0 }
            if (!cfg.sendEnabled || !hasUplink) {
                val ctx = appContext ?: return
                startLeg(ctx, cfg.copy(sendEnabled = true), null)
            }
        } else {
            if (cfg.sendEnabled) {
                leg.cfg = cfg.copy(sendEnabled = false)
                leg.sessions.forEach { s ->
                    if (s.sendId != 0) {
                        leg.scope.launch { s.stopUplink() }
                    }
                }
            }
        }
    }

    /** Feed captured PCM (stereo 16 bit 48 kHz) to every accepted uplink. */
    fun sendPcm(pcm: ByteArray) {
        val leg = listenLeg ?: return
        val socket = leg.udp ?: return
        synchronized(sendLock) {
            for (s in leg.sessions) {
                if (!s.sendActive) {
                    continue
                }
                val addr = s.peerUdp ?: continue
                var offset = 0
                while (offset < pcm.size) {
                    val size = min(PeerProtocol.MAX_PAYLOAD, pcm.size - offset)
                    val buffer = ByteBuffer.allocate(PeerProtocol.UDP_HEADER_SIZE + size)
                        .order(ByteOrder.LITTLE_ENDIAN)
                    buffer.putInt(s.sendId)
                    buffer.putInt(s.outSeq++)
                    buffer.putLong(System.nanoTime())
                    buffer.put(pcm, offset, size)
                    try {
                        socket.send(DatagramPacket(buffer.array(), buffer.position(), addr))
                    } catch (e: Exception) {
                        AppLog.e(tag, "udp send failed: ${e.message}", e)
                        return
                    }
                    offset += size
                }
            }
        }
    }

    private fun localCaps(of: Config): Int {
        var caps = PeerProtocol.CAP_PLAY or
            PeerProtocol.CAP_ENC_F32 or PeerProtocol.CAP_ENC_S8 or
            PeerProtocol.CAP_ENC_S16 or PeerProtocol.CAP_ENC_S24 or PeerProtocol.CAP_ENC_S32
        if (of.sendEnabled) {
            caps = caps or PeerProtocol.CAP_CAPTURE
        }
        return caps
    }

    private fun desiredFormat(): Client.AudioFormat = Client.AudioFormat.newBuilder()
        .setEncoding(Client.AudioFormat.Encoding.ENCODING_PCM_16BIT)
        .setChannels(2)
        .setSampleRate(48000)
        .build()

    private suspend fun listenLoop(leg: Leg) {
        val cfg = leg.cfg
        while (leg.running) {
            try {
                val server = aSocket(leg.selector).tcp()
                    .bind(io.ktor.network.sockets.InetSocketAddress("0.0.0.0", cfg.port))
                leg.serverSocket = server
                Log.d(tag, "listening on :${cfg.port}")
                status()
                while (leg.running) {
                    val socket = server.accept()
                    leg.scope.launch {
                        PeerSession(socket, PeerProtocol.ROLE_LISTENER, leg).run()
                    }
                }
            } catch (e: Exception) {
                if (!leg.running) {
                    break
                }
                Log.d(tag, "listen failed: ${e.message}")
                statusMessage("listen :${cfg.port} failed: ${e.message}, retry in 5s")
                try {
                    leg.serverSocket?.close()
                } catch (_: Exception) {
                }
                leg.serverSocket = null
                delay(5000)
            }
        }
    }

    private suspend fun dialLoop(leg: Leg) {
        val cfg = leg.cfg
        var backoff = 1
        while (leg.running) {
            val began = SystemClock.elapsedRealtime()
            status()
            try {
                val socket = withTimeout(3000) {
                    aSocket(leg.selector).tcp().connect(cfg.host, cfg.port)
                }
                PeerSession(socket, PeerProtocol.ROLE_DIALER, leg).run()
            } catch (e: Exception) {
                if (!leg.running) {
                    break
                }
                Log.d(tag, "connect failed: ${e.message}")
                statusMessage("${e.message ?: "connect failed"}, retry in ${backoff}s")
            }
            if (!leg.running) {
                break
            }
            if (SystemClock.elapsedRealtime() - began > 30000) {
                backoff = 1 // stable session, reset backoff
            }
            delay(backoff * 1000L)
            backoff = min(backoff * 2, 15)
        }
    }

    private fun udpRecvLoop(leg: Leg) {
        val buffer = ByteArray(65536)
        val packet = DatagramPacket(buffer, buffer.size)
        while (leg.running) {
            try {
                leg.udp?.receive(packet) ?: break
            } catch (e: Exception) {
                break
            }
            if (packet.length < PeerProtocol.UDP_HEADER_SIZE) {
                continue
            }
            val bb = ByteBuffer.wrap(buffer, 0, packet.length).order(ByteOrder.LITTLE_ENDIAN)
            val id = bb.int
            // Header-only datagrams are punches/pings and belong to the uplink
            // we send on; datagrams with payload are inbound audio tagged with
            // the id we allocated. Matching both ids at once could cross-wire
            // two streams whose counters happen to line up.
            val session = if (packet.length == PeerProtocol.UDP_HEADER_SIZE) {
                leg.sessions.find { it.sendId == id && id != 0 && it.sendActive }
                    ?: leg.sessions.find { it.recvId == id && id != 0 }
            } else {
                leg.sessions.find { it.recvId == id && id != 0 }
                    ?: leg.sessions.find { it.sendId == id && id != 0 && it.sendActive }
            } ?: continue
            session.lastRx = SystemClock.elapsedRealtime()
            // Follow NAT rebinds: the peer's audio source address is authoritative.
            val from = InetSocketAddress(packet.address, packet.port)
            if (session.peerUdp != from) {
                session.peerUdp = from
            }
            if (packet.length == PeerProtocol.UDP_HEADER_SIZE) {
                continue // PING
            }
            if (!session.recvActive) {
                continue
            }
            val payload = ByteBuffer.wrap(buffer.copyOfRange(PeerProtocol.UDP_HEADER_SIZE, packet.length))
                .order(ByteOrder.LITTLE_ENDIAN)
            val cb = callback ?: continue
            leg.scope.launch(audioDispatcher) {
                try {
                    cb.onAudioData(payload)
                } catch (e: Exception) {
                    Log.d(tag, "onAudioData: ${e.message}")
                }
            }
        }
        Log.d(tag, "udp recv loop ended")
    }

    private fun status() {
        val ctx = appContext ?: return
        val l = listenLeg
        val c = connectLeg
        if (l == null && c == null) {
            statusMessage(ctx.getString(R.string.label_stopped))
            return
        }
        val parts = mutableListOf<String>()
        l?.let {
            val endpoint = ctx.getString(R.string.label_port) + " " + it.cfg.port
            val n = it.sessions.size
            parts += if (n > 0) ctx.getString(R.string.label_connected_n, n) + " · " + endpoint
            else ctx.getString(R.string.label_listening) + " · " + endpoint
        }
        c?.let {
            val endpoint = "${it.cfg.host}:${it.cfg.port}"
            val n = it.sessions.size
            parts += if (n > 0) ctx.getString(R.string.label_connected_n, n) + " · " + endpoint
            else ctx.getString(R.string.label_connecting) + " " + endpoint
        }
        statusMessage(parts.joinToString(" | "))
    }

    private fun statusMessage(text: String) {
        val cb = callback ?: return
        mainScope.launch {
            try {
                cb.onStatus(text)
            } catch (_: Exception) {
            }
        }
    }

    /**
     * IPv4 the peer can actually reach us at, host order, 0 when unknown.
     * A throwaway UDP socket is connect()ed to the peer so the kernel picks
     * the right egress interface; connect() on UDP sends nothing. Loopback
     * is reported as 0 because advertising it would be meaningless to a peer.
     */
    private fun localIpv4Toward(peer: InetSocketAddress): Int {
        return try {
            DatagramSocket().use { probe ->
                probe.connect(peer.address, peer.port)
                val addr = probe.localAddress
                if (addr is Inet4Address && !addr.isLoopbackAddress) {
                    ByteBuffer.wrap(addr.address).order(ByteOrder.BIG_ENDIAN).int
                } else {
                    0
                }
            }
        } catch (_: Exception) {
            0
        }
    }

    private fun rejectText(ctx: Context, reason: Int): String = when (reason) {
        PeerProtocol.REJECT_BUSY -> ctx.getString(R.string.label_reject_busy)
        PeerProtocol.REJECT_NO_CAPTURE -> ctx.getString(R.string.label_reject_no_capture)
        PeerProtocol.REJECT_UNSUPPORTED_FORMAT -> ctx.getString(R.string.label_reject_format)
        PeerProtocol.REJECT_VERSION -> ctx.getString(R.string.label_reject_version)
        else -> ctx.getString(R.string.label_reject_generic, reason)
    }

    private fun acquireLocks(ctx: Context) {
        try {
            val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "audio-share:session").apply {
                acquire()
            }
            val wm = ctx.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                @Suppress("DEPRECATION")
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = wm.createWifiLock(mode, "audio-share:wifi").apply { acquire() }
        } catch (e: Exception) {
            Log.d(tag, "acquire locks failed: ${e.message}")
        }
    }

    private fun releaseLocks() {
        try {
            wakeLock?.takeIf { it.isHeld }?.release()
        } catch (_: Exception) {
        }
        wakeLock = null
        try {
            wifiLock?.takeIf { it.isHeld }?.release()
        } catch (_: Exception) {
        }
        wifiLock = null
    }

    /**
     * With "send microphone" saved, bring the capture service up together
     * with the session (boot / quick settings tile). Internal audio needs a
     * fresh MediaProjection token, so it can only be started from the UI.
     */
    private fun maybeAutoStartCapture(ctx: Context, cfg: Config) {
        if (!cfg.sendEnabled || CaptureService.isRunning) {
            return
        }
        mainScope.launch {
            try {
                val source = ctx.appSettingsDataStore.data.first()[stringPreferencesKey(AppSettingsKeys.SEND_SOURCE)]
                if (source == SendSource.MIC) {
                    val intent = Intent(ctx, CaptureService::class.java).apply {
                        action = CaptureService.ACTION_START
                        putExtra(CaptureService.EXTRA_SOURCE, CaptureService.SOURCE_MIC)
                    }
                    ContextCompat.startForegroundService(ctx, intent)
                }
            } catch (e: Exception) {
                Log.d(tag, "auto start capture failed: ${e.message}")
            }
        }
    }

    /**
     * Playback callbacks touch ExoPlayer state, which is pinned to the main
     * looper (SimpleBasePlayer throws on any other thread), so every player
     * facing callback is marshalled over.
     */
    private suspend fun onMain(block: suspend () -> Unit) {
        withContext(Dispatchers.Main) { block() }
    }

    private fun formatSupported(format: Client.AudioFormat): Boolean {
        val encOk = when (format.encoding) {
            Client.AudioFormat.Encoding.ENCODING_PCM_FLOAT,
            Client.AudioFormat.Encoding.ENCODING_PCM_8BIT,
            Client.AudioFormat.Encoding.ENCODING_PCM_16BIT -> true
            Client.AudioFormat.Encoding.ENCODING_PCM_24BIT,
            Client.AudioFormat.Encoding.ENCODING_PCM_32BIT ->
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
            else -> false
        }
        return encOk && format.channels in 1..8 && format.sampleRate in 8000..192000
    }

    /**
     * One TCP connection. Both roles run the exact same state machine; only
     * the initial peer UDP guess differs. It is a plain nested class (Kotlin
     * forbids `inner` inside an object), so every shared field is reached
     * through the SessionManager singleton.
     */
    private class PeerSession(val tcp: Socket, val role: Int, val leg: Leg) {
        private val cfg: Config get() = leg.cfg
        private val read = tcp.openReadChannel()
        private val write = tcp.openWriteChannel()
        private val writeMutex = Mutex()
        val remote: InetSocketAddress = tcp.remoteAddress.toJavaAddress() as InetSocketAddress

        @Volatile
        var peerCaps = 0

        @Volatile
        var recvId = 0

        @Volatile
        var recvActive = false

        @Volatile
        var sendId = 0

        @Volatile
        var sendActive = false

        @Volatile
        var peerUdp: InetSocketAddress? = null

        @Volatile
        var lastRx = SystemClock.elapsedRealtime()

        var outSeq = 0 // guarded by SessionManager.sendLock

        suspend fun run() {
            try {
                withTimeout(PeerProtocol.HANDSHAKE_TIMEOUT_MS) {
                    // Both ends write HELLO first, then read; TCP is full
                    // duplex so this cannot deadlock.
                    write.writeHello(role, SessionManager.localCaps(cfg), PeerProtocol.DEFAULT_MTU)
                    if (read.readCmd() != PeerProtocol.CMD_HELLO) {
                        throw IOException("bad hello")
                    }
                    val hello = read.readHello()
                    if (hello.magic != PeerProtocol.MAGIC || hello.version != PeerProtocol.VERSION) {
                        write.writeBye(PeerProtocol.REJECT_VERSION)
                        throw IOException("protocol mismatch (version=${hello.version})")
                    }
                    peerCaps = hello.caps
                    write.writeHelloAck(SessionManager.localCaps(cfg))
                    if (read.readCmd() != PeerProtocol.CMD_HELLO_ACK) {
                        throw IOException("bad hello ack")
                    }
                    read.readHelloAck()
                }
            } catch (e: Exception) {
                Log.d(SessionManager.tag, "handshake with $remote failed: ${e.message}")
                closeTcp()
                return
            }

            Log.d(SessionManager.tag, "session ready with $remote (caps=0x${peerCaps.toString(16)})")
            if (role == PeerProtocol.ROLE_DIALER) {
                // The listener binds UDP on the same port as TCP.
                peerUdp = remote
            }
            leg.sessions.add(this)
            SessionManager.status()

            // Only the receiver asks for inbound audio. The listener never
            // plays: requesting the peer's microphone here would echo the
            // room (or our own speaker) back through the local speaker.
            if (cfg.mode == MODE_CONNECT &&
                peerCaps and PeerProtocol.CAP_CAPTURE != 0 &&
                SessionManager.playbackOwner == null
            ) {
                try {
                    requestInbound()
                } catch (e: Exception) {
                    Log.d(SessionManager.tag, "setup failed: ${e.message}")
                }
            }

            val heartbeat = leg.scope.launch { heartbeatLoop() }
            try {
                readLoop()
            } catch (e: Exception) {
                Log.d(SessionManager.tag, "session $remote ended: ${e.message}")
            } finally {
                heartbeat?.cancel()
                close()
            }
        }

        suspend fun requestInbound() {
            recvId = SessionManager.nextRecvId.getAndIncrement()
            val port = leg.udp?.localPort ?: 0
            val clientIp = SessionManager.localIpv4Toward(remote)
            writeMutex.withLock {
                write.writeStreamSetup(
                    recvId,
                    port,
                    PeerProtocol.DEFAULT_MTU,
                    clientIp,
                    SessionManager.desiredFormat()
                )
            }
            Log.d(SessionManager.tag, "requested inbound stream $recvId from $remote")
        }

        suspend fun stopUplink() {
            val id = sendId
            if (id == 0) {
                return
            }
            try {
                writeMutex.withLock { write.writeStreamId(PeerProtocol.CMD_STREAM_STOP, id) }
            } catch (_: Exception) {
            }
            sendId = 0
            sendActive = false
        }

        private suspend fun readLoop() {
            while (true) {
                val cmd = read.readCmd()
                lastRx = SystemClock.elapsedRealtime()
                when (cmd) {
                    PeerProtocol.CMD_HEARTBEAT -> {}

                    PeerProtocol.CMD_BYE -> {
                        val reason = read.readIntLE()
                        Log.d(SessionManager.tag, "peer $remote said bye (reason=$reason)")
                        break
                    }

                    PeerProtocol.CMD_STREAM_SETUP -> {
                        val body = read.readStreamSetupBody()
                        read.readAudioFormat() // desired format; we always send PCM16/2/48000
                        if (!cfg.sendEnabled || !SessionManager.captureActive) {
                            writeMutex.withLock {
                                write.writeStreamReject(body.recvId, PeerProtocol.REJECT_NO_CAPTURE)
                            }
                            continue
                        }
                        // One microphone feeds any number of receivers: the
                        // listener side does not arbitrate the uplink, it
                        // fans the same captured PCM out to every accepted
                        // stream (see sendPcm).
                        sendId = body.recvId
                        // A tunnel that terminates the TCP connection on a
                        // local proxy makes the peer address loopback; then
                        // push audio to the address the peer advertised.
                        val peerAddress = if (remote.address.isLoopbackAddress && body.clientIp != 0) {
                            val raw = byteArrayOf(
                                (body.clientIp ushr 24).toByte(),
                                (body.clientIp ushr 16).toByte(),
                                (body.clientIp ushr 8).toByte(),
                                body.clientIp.toByte()
                            )
                            InetAddress.getByAddress(raw)
                        } else {
                            remote.address
                        }
                        peerUdp = InetSocketAddress(peerAddress, body.udpPort)
                        writeMutex.withLock {
                            write.writeStreamId(PeerProtocol.CMD_STREAM_ACCEPT, body.recvId)
                        }
                        sendActive = true
                        // Announce the format we really produce; the Android
                        // capture is always PCM16 / 48 kHz / stereo.
                        writeMutex.withLock {
                            write.writeStreamStart(sendId, SessionManager.desiredFormat())
                        }
                        Log.d(tag, "outbound stream $sendId to $peerUdp")
                    }

                    PeerProtocol.CMD_STREAM_ACCEPT -> {
                        val id = read.readIntLE()
                        Log.d(SessionManager.tag, "peer $remote accepted our inbound request $id")
                    }

                    PeerProtocol.CMD_STREAM_REJECT -> {
                        val body = read.readStreamReject()
                        Log.d(SessionManager.tag, "peer $remote rejected stream ${body.streamId} (reason=${body.reason})")
                        if (body.streamId == recvId) {
                            recvId = 0
                        }
                        SessionManager.appContext?.let {
                            SessionManager.statusMessage(SessionManager.rejectText(it, body.reason))
                        }
                    }

                    PeerProtocol.CMD_STREAM_START -> {
                        val id = read.readIntLE()
                        val format = read.readAudioFormat()
                            ?: throw IOException("invalid stream format")
                        if (id != recvId || !SessionManager.formatSupported(format)) {
                            val reason = if (id != recvId) {
                                PeerProtocol.REJECT_UNSPECIFIED
                            } else {
                                PeerProtocol.REJECT_UNSUPPORTED_FORMAT
                            }
                            writeMutex.withLock {
                                write.writeStreamReject(id, reason)
                                write.writeStreamId(PeerProtocol.CMD_STREAM_STOP, id)
                            }
                            continue
                        }
                        // Defensive: a listener must never start playback.
                        if (cfg.mode == MODE_LISTEN) {
                            writeMutex.withLock {
                                write.writeStreamReject(id, PeerProtocol.REJECT_BUSY)
                                write.writeStreamId(PeerProtocol.CMD_STREAM_STOP, id)
                            }
                            continue
                        }
                        val owner = SessionManager.playbackOwner
                        if (owner != null && owner !== this) {
                            writeMutex.withLock {
                                write.writeStreamReject(id, PeerProtocol.REJECT_BUSY)
                                write.writeStreamId(PeerProtocol.CMD_STREAM_STOP, id)
                            }
                            continue
                        }
                        try {
                            SessionManager.onMain { SessionManager.callback?.onPlaybackFormat(format) }
                        } catch (e: Exception) {
                            Log.d(SessionManager.tag, "start playback failed: ${e.message}")
                            writeMutex.withLock {
                                write.writeStreamReject(id, PeerProtocol.REJECT_INTERNAL)
                                write.writeStreamId(PeerProtocol.CMD_STREAM_STOP, id)
                            }
                            continue
                        }
                        SessionManager.playbackOwner = this
                        recvActive = true
                        Log.d(
                            SessionManager.tag,
                            "inbound stream $id started: ${format.sampleRate} Hz, ${format.channels} ch"
                        )
                        SessionManager.onMain { SessionManager.callback?.onPlaybackStarted() }
                    }

                    PeerProtocol.CMD_STREAM_STOP -> {
                        val id = read.readIntLE()
                        if (id == recvId && recvActive) {
                            releasePlayback()
                            Log.d(SessionManager.tag, "inbound stream $id stopped by peer")
                        }
                    }

                    else -> throw IOException("unknown cmd $cmd")
                }
            }
        }

        private suspend fun heartbeatLoop() {
            var tick = 0
            while (true) {
                delay(PeerProtocol.HEARTBEAT_INTERVAL_MS)
                if (SystemClock.elapsedRealtime() - lastRx > PeerProtocol.HEARTBEAT_TIMEOUT_MS) {
                    Log.d(SessionManager.tag, "heartbeat timeout $remote")
                    closeTcp()
                    break
                }
                writeMutex.withLock { write.writeCmd(PeerProtocol.CMD_HEARTBEAT) }
                // Header-only PING every 6 s keeps NAT / VPN mappings alive.
                if (++tick % 2 == 0) {
                    sendPing()
                }
            }
        }

        private fun sendPing() {
            val socket = leg.udp ?: return
            val addr = peerUdp ?: return
            val id = if (sendId != 0) sendId else recvId
            if (id == 0) {
                return
            }
            synchronized(SessionManager.sendLock) {
                val buffer = ByteBuffer.allocate(PeerProtocol.UDP_HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
                buffer.putInt(id)
                buffer.putInt(PeerProtocol.PING_SEQ)
                buffer.putLong(System.nanoTime())
                try {
                    socket.send(DatagramPacket(buffer.array(), buffer.position(), addr))
                } catch (_: Exception) {
                }
            }
        }

        private suspend fun releasePlayback() {
            recvActive = false
            if (SessionManager.playbackOwner === this) {
                SessionManager.playbackOwner = null
                SessionManager.onMain { SessionManager.callback?.onPlaybackStopped() }
            }
        }

        fun closeTcp() {
            try {
                tcp.close()
            } catch (_: Exception) {
            }
        }

        private fun close() {
            if (!leg.sessions.remove(this)) {
                return
            }
            Log.d(SessionManager.tag, "close $remote")
            val wasPlaybackOwner = SessionManager.playbackOwner === this
            recvActive = false
            if (wasPlaybackOwner) {
                SessionManager.playbackOwner = null
                SessionManager.mainScope.launch {
                    try {
                        SessionManager.callback?.onPlaybackStopped()
                    } catch (_: Exception) {
                    }
                }
            }
            sendId = 0
            sendActive = false
            closeTcp()
            SessionManager.status()
        }
    }
}