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
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.math.min

/**
 * Owns the peer session(s) for the whole app.
 *
 * - connect mode: one dialer session with exponential backoff reconnect.
 * - listen mode: TCP accept loop, one session per peer, downlink fan-out.
 *
 * After the v2 handshake both directions are symmetric: we request inbound
 * audio with STREAM_SETUP and answer the peer's SETUP when capture is active.
 * Playback and uplink each have a single owner; extra streams get BUSY.
 */
object SessionManager {

    private val tag = SessionManager::class.simpleName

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

    @Volatile
    var isRunning = false
        private set

    @Volatile
    var captureActive = false
        private set

    private var appContext: Context? = null
    private var scope: CoroutineScope? = null
    private var selectorManager: SelectorManager? = null
    private var serverSocket: ServerSocket? = null
    private var udp: DatagramSocket? = null
    private var udpThread: Thread? = null

    @Volatile
    private var config: Config? = null
    private var callback: Callback? = null

    private val sessions = CopyOnWriteArrayList<PeerSession>()
    private val nextRecvId = AtomicInteger(1)

    @Volatile
    private var playbackOwner: PeerSession? = null

    @Volatile
    private var uplinkOwner: PeerSession? = null

    private val sendLock = Any()
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    // Single thread keeps PCM callbacks ordered and the prebuffer state safe.
    @OptIn(ExperimentalCoroutinesApi::class)
    private val audioDispatcher = Dispatchers.IO.limitedParallelism(1)

    val sessionCount: Int get() = sessions.size

    fun start(context: Context, config: Config, callback: Callback) {
        stop()
        Log.d(tag, "start mode=${config.mode} host=${config.host} port=${config.port} send=${config.sendEnabled}")

        val ctx = context.applicationContext
        appContext = ctx
        this.config = config
        this.callback = callback

        scope = CoroutineScope(
            SupervisorJob() + Dispatchers.IO + CoroutineName("SessionManager") +
                CoroutineExceptionHandler { _, cause ->
                    Log.d(tag, cause.stackTraceToString())
                }
        )
        selectorManager = SelectorManager(Dispatchers.IO)

        try {
            udp = if (config.mode == MODE_LISTEN) {
                DatagramSocket(config.port)
            } else {
                DatagramSocket()
            }
        } catch (e: Exception) {
            Log.d(tag, "bind udp failed: ${e.message}")
            val cb = callback
            kotlinx.coroutines.MainScope().launch {
                try {
                    cb?.onStatus("bind udp :${config.port} failed: ${e.message}")
                } catch (_: Exception) {
                }
            }
            scope?.cancel()
            scope = null
            selectorManager?.close()
            selectorManager = null
            return
        }
        isRunning = true
        udpThread = thread(name = "SessionUdpRecv") { udpRecvLoop() }

        acquireLocks(ctx)

        if (config.mode == MODE_LISTEN) {
            scope!!.launch { listenLoop() }
        } else {
            scope!!.launch { dialLoop() }
        }
        status()
        maybeAutoStartCapture()
    }

    fun stop() {
        if (!isRunning && scope == null) {
            return
        }
        Log.d(tag, "stop")
        isRunning = false
        scope?.cancel()
        scope = null
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
        selectorManager?.close()
        selectorManager = null
        try {
            udp?.close()
        } catch (_: Exception) {
        }
        udp = null
        udpThread?.join(500)
        udpThread = null
        sessions.forEach { it.closeTcp() }
        sessions.clear()
        playbackOwner = null
        uplinkOwner = null
        releaseLocks()
    }

    /**
     * Called by CaptureService when the microphone / internal capture starts
     * or stops. Turning capture on re-handshakes so the peer asks for our
     * audio again; turning it off stops the outbound streams in place.
     */
    fun setCaptureActive(active: Boolean) {
        captureActive = active
        val cfg = config ?: return
        if (!isRunning) {
            return
        }
        if (active) {
            val hasUplink = sessions.any { it.sendId != 0 }
            if (!cfg.sendEnabled || !hasUplink) {
                val ctx = appContext ?: return
                val cb = callback ?: return
                start(ctx, cfg.copy(sendEnabled = true), cb)
            }
        } else {
            if (cfg.sendEnabled) {
                config = cfg.copy(sendEnabled = false)
                sessions.forEach { s ->
                    if (s.sendId != 0) {
                        scope?.launch { s.stopUplink() }
                    }
                }
                uplinkOwner = null
            }
        }
    }

    /** Feed captured PCM (stereo 16 bit 48 kHz) to every accepted uplink. */
    fun sendPcm(pcm: ByteArray) {
        if (!isRunning) {
            return
        }
        val socket = udp ?: return
        synchronized(sendLock) {
            for (s in sessions) {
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
                        Log.d(tag, "udp send failed: ${e.message}")
                        return
                    }
                    offset += size
                }
            }
        }
    }

    private fun localCaps(): Int {
        var caps = PeerProtocol.CAP_PLAY or
            PeerProtocol.CAP_ENC_F32 or PeerProtocol.CAP_ENC_S8 or
            PeerProtocol.CAP_ENC_S16 or PeerProtocol.CAP_ENC_S24 or PeerProtocol.CAP_ENC_S32
        if (config?.sendEnabled == true) {
            caps = caps or PeerProtocol.CAP_CAPTURE
        }
        return caps
    }

    private fun desiredFormat(): Client.AudioFormat = Client.AudioFormat.newBuilder()
        .setEncoding(Client.AudioFormat.Encoding.ENCODING_PCM_16BIT)
        .setChannels(2)
        .setSampleRate(48000)
        .build()

    private fun uplinkFormat(): Client.AudioFormat = desiredFormat()

    private fun listenLoop() {
        val cfg = config ?: return
        scope!!.launch {
            while (isRunning) {
                try {
                    serverSocket = aSocket(selectorManager!!).tcp()
                        .bind(io.ktor.network.sockets.InetSocketAddress("0.0.0.0", cfg.port))
                    Log.d(tag, "listening on :${cfg.port}")
                    status()
                    while (isRunning) {
                        val socket = serverSocket!!.accept()
                        scope!!.launch {
                            PeerSession(socket, PeerProtocol.ROLE_LISTENER).run()
                        }
                    }
                } catch (e: Exception) {
                    if (!isRunning) {
                        break
                    }
                    Log.d(tag, "listen failed: ${e.message}")
                    statusMessage("listen :${cfg.port} failed: ${e.message}, retry in 5s")
                    try {
                        serverSocket?.close()
                    } catch (_: Exception) {
                    }
                    serverSocket = null
                    delay(5000)
                }
            }
        }
    }

    private fun dialLoop() {
        val cfg = config ?: return
        scope!!.launch {
            var backoff = 1
            while (isRunning) {
                val began = SystemClock.elapsedRealtime()
                status()
                try {
                    val socket = withTimeout(3000) {
                        aSocket(selectorManager!!).tcp().connect(cfg.host, cfg.port)
                    }
                    PeerSession(socket, PeerProtocol.ROLE_DIALER).run()
                } catch (e: Exception) {
                    if (!isRunning) {
                        break
                    }
                    Log.d(tag, "connect failed: ${e.message}")
                    statusMessage("${e.message ?: "connect failed"}, retry in ${backoff}s")
                }
                if (!isRunning) {
                    break
                }
                if (SystemClock.elapsedRealtime() - began > 30000) {
                    backoff = 1 // stable session, reset backoff
                }
                delay(backoff * 1000L)
                backoff = min(backoff * 2, 15)
            }
        }
    }

    private fun udpRecvLoop() {
        val buffer = ByteArray(65536)
        val packet = DatagramPacket(buffer, buffer.size)
        while (isRunning) {
            try {
                udp?.receive(packet) ?: break
            } catch (e: Exception) {
                break
            }
            if (packet.length < PeerProtocol.UDP_HEADER_SIZE) {
                continue
            }
            val bb = ByteBuffer.wrap(buffer, 0, packet.length).order(ByteOrder.LITTLE_ENDIAN)
            val id = bb.int
            val session = sessions.find { it.recvId == id } ?: continue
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
            scope?.launch(audioDispatcher) {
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
        val cfg = config ?: return
        val n = sessions.size
        val endpoint = if (cfg.mode == MODE_LISTEN) ":${cfg.port}" else "${cfg.host}:${cfg.port}"
        val text = when {
            n > 0 -> ctx.getString(R.string.label_connected_n, n) + " " + endpoint
            cfg.mode == MODE_LISTEN -> ctx.getString(R.string.label_listening) + " " + endpoint
            else -> ctx.getString(R.string.label_connecting) + " " + endpoint
        }
        statusMessage(text)
    }

    private fun statusMessage(text: String) {
        val cb = callback ?: return
        scope?.launch(Dispatchers.Main) {
            try {
                cb.onStatus(text)
            } catch (_: Exception) {
            }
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
    private fun maybeAutoStartCapture() {
        val ctx = appContext ?: return
        if (config?.sendEnabled != true || CaptureService.isRunning) {
            return
        }
        scope?.launch {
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
     * the initial peer UDP guess differs.
     */
    private inner class PeerSession(val tcp: Socket, val role: Int) {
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

        var outSeq = 0 // guarded by sendLock

        suspend fun run() {
            try {
                withTimeout(PeerProtocol.HANDSHAKE_TIMEOUT_MS) {
                    // Both ends write HELLO first, then read; TCP is full
                    // duplex so this cannot deadlock.
                    write.writeHello(role, localCaps(), PeerProtocol.DEFAULT_MTU)
                    if (read.readCmd() != PeerProtocol.CMD_HELLO) {
                        throw IOException("bad hello")
                    }
                    val hello = read.readHello()
                    if (hello.magic != PeerProtocol.MAGIC || hello.version != PeerProtocol.VERSION) {
                        write.writeBye(PeerProtocol.REJECT_VERSION)
                        throw IOException("protocol mismatch (version=${hello.version})")
                    }
                    peerCaps = hello.caps
                    write.writeHelloAck(localCaps())
                    if (read.readCmd() != PeerProtocol.CMD_HELLO_ACK) {
                        throw IOException("bad hello ack")
                    }
                    read.readHelloAck()
                }
            } catch (e: Exception) {
                Log.d(tag, "handshake with $remote failed: ${e.message}")
                closeTcp()
                return
            }

            Log.d(tag, "session ready with $remote (caps=0x${peerCaps.toString(16)})")
            if (role == PeerProtocol.ROLE_DIALER) {
                // The listener binds UDP on the same port as TCP.
                peerUdp = remote
            }
            sessions.add(this)
            status()

            if (peerCaps and PeerProtocol.CAP_CAPTURE != 0) {
                try {
                    requestInbound()
                } catch (e: Exception) {
                    Log.d(tag, "setup failed: ${e.message}")
                }
            }

            val heartbeat = scope!!.launch { heartbeatLoop() }
            try {
                readLoop()
            } catch (e: Exception) {
                Log.d(tag, "session $remote ended: ${e.message}")
            } finally {
                heartbeat.cancel()
                close()
            }
        }

        suspend fun requestInbound() {
            recvId = nextRecvId.getAndIncrement()
            writeMutex.withLock {
                write.writeStreamSetup(recvId, udp?.localPort ?: 0, PeerProtocol.DEFAULT_MTU, desiredFormat())
            }
            Log.d(tag, "requested inbound stream $recvId from $remote")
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
            if (uplinkOwner === this) {
                uplinkOwner = null
            }
        }

        private suspend fun readLoop() {
            while (true) {
                val cmd = read.readCmd()
                lastRx = SystemClock.elapsedRealtime()
                when (cmd) {
                    PeerProtocol.CMD_HEARTBEAT -> {}

                    PeerProtocol.CMD_BYE -> {
                        val reason = read.readIntLE()
                        Log.d(tag, "peer $remote said bye (reason=$reason)")
                        break
                    }

                    PeerProtocol.CMD_STREAM_SETUP -> {
                        val body = read.readStreamSetupBody()
                        read.readAudioFormat() // desired format; we always send PCM16/2/48000
                        if (config?.sendEnabled != true || !captureActive) {
                            writeMutex.withLock {
                                write.writeStreamReject(body.recvId, PeerProtocol.REJECT_NO_CAPTURE)
                            }
                            continue
                        }
                        val owner = uplinkOwner
                        if (owner != null && owner !== this) {
                            writeMutex.withLock {
                                write.writeStreamReject(body.recvId, PeerProtocol.REJECT_BUSY)
                            }
                            continue
                        }
                        sendId = body.recvId
                        peerUdp = InetSocketAddress(remote.address, body.udpPort)
                        writeMutex.withLock {
                            write.writeStreamId(PeerProtocol.CMD_STREAM_ACCEPT, body.recvId)
                            write.writeStreamStart(sendId, uplinkFormat())
                        }
                        sendActive = true
                        uplinkOwner = this
                        Log.d(tag, "outbound stream $sendId to $peerUdp")
                    }

                    PeerProtocol.CMD_STREAM_ACCEPT -> {
                        val id = read.readIntLE()
                        Log.d(tag, "peer $remote accepted our inbound request $id")
                    }

                    PeerProtocol.CMD_STREAM_REJECT -> {
                        val body = read.readStreamReject()
                        Log.d(tag, "peer $remote rejected stream ${body.streamId} (reason=${body.reason})")
                        if (body.streamId == recvId) {
                            recvId = 0
                        }
                        appContext?.let { statusMessage(rejectText(it, body.reason)) }
                    }

                    PeerProtocol.CMD_STREAM_START -> {
                        val id = read.readIntLE()
                        val format = read.readAudioFormat()
                            ?: throw IOException("invalid stream format")
                        if (id != recvId || !formatSupported(format)) {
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
                        val owner = playbackOwner
                        if (owner != null && owner !== this) {
                            writeMutex.withLock {
                                write.writeStreamReject(id, PeerProtocol.REJECT_BUSY)
                                write.writeStreamId(PeerProtocol.CMD_STREAM_STOP, id)
                            }
                            continue
                        }
                        try {
                            callback?.onPlaybackFormat(format)
                        } catch (e: Exception) {
                            Log.d(tag, "start playback failed: ${e.message}")
                            writeMutex.withLock {
                                write.writeStreamReject(id, PeerProtocol.REJECT_INTERNAL)
                                write.writeStreamId(PeerProtocol.CMD_STREAM_STOP, id)
                            }
                            continue
                        }
                        playbackOwner = this
                        recvActive = true
                        Log.d(tag, "inbound stream $id started: ${format.sampleRate} Hz, ${format.channels} ch")
                        callback?.onPlaybackStarted()
                    }

                    PeerProtocol.CMD_STREAM_STOP -> {
                        val id = read.readIntLE()
                        if (id == recvId && recvActive) {
                            releasePlayback()
                            Log.d(tag, "inbound stream $id stopped by peer")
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
                    Log.d(tag, "heartbeat timeout $remote")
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
            val socket = udp ?: return
            val addr = peerUdp ?: return
            val id = if (sendId != 0) sendId else recvId
            if (id == 0) {
                return
            }
            synchronized(sendLock) {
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
            if (playbackOwner === this) {
                playbackOwner = null
                callback?.onPlaybackStopped()
            }
        }

        fun closeTcp() {
            try {
                tcp.close()
            } catch (_: Exception) {
            }
        }

        private fun close() {
            if (!sessions.remove(this)) {
                return
            }
            Log.d(tag, "close $remote")
            val wasPlaybackOwner = playbackOwner === this
            recvActive = false
            if (wasPlaybackOwner) {
                playbackOwner = null
                scope?.launch {
                    try {
                        callback?.onPlaybackStopped()
                    } catch (_: Exception) {
                    }
                }
            }
            if (uplinkOwner === this) {
                uplinkOwner = null
            }
            sendId = 0
            sendActive = false
            closeTcp()
            status()
            // Playback is free again: ask another connected peer for audio.
            if (wasPlaybackOwner && playbackOwner == null) {
                val next = sessions.firstOrNull { it.peerCaps and PeerProtocol.CAP_CAPTURE != 0 }
                if (next != null) {
                    scope?.launch {
                        try {
                            next.requestInbound()
                        } catch (_: Exception) {
                        }
                    }
                }
            }
        }
    }
}