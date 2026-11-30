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

import android.util.Log
import io.github.mkckr0.audio_share_app.pb.Client
import java.io.DataInputStream
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread

/**
 * Sends the phone's audio to the PC.
 *
 * It opens its own TCP session (the playback session stays untouched), asks the
 * server for an uplink stream id with CMD_START_CAPTURE, then streams PCM over
 * UDP with the 16 byte header: stream id, sequence, timestamp.
 */
class CaptureClient {

    private val tag = CaptureClient::class.simpleName

    @Volatile
    private var running = false
    private var socket: Socket? = null
    private var udp: DatagramSocket? = null
    private var worker: Thread? = null

    @Volatile
    private var streamId = 0
    private var seq = 0

    private val sendLock = Any()

    companion object {
        const val SAMPLE_RATE = 48000
        const val CHANNELS = 2
        private const val HEADER_SIZE = 16
        // Keep a datagram under the 1280 byte tunnel MTU (1280 - 20 - 8 - 16).
        private const val MAX_PAYLOAD = 1200
    }

    fun start(host: String, port: Int, onError: (String) -> Unit) {
        stop()

        worker = thread(name = "CaptureClient") {
            try {
                val format = Client.AudioFormat.newBuilder()
                    .setEncoding(Client.AudioFormat.Encoding.ENCODING_PCM_16BIT)
                    .setChannels(CHANNELS)
                    .setSampleRate(SAMPLE_RATE)
                    .build()
                    .toByteArray()

                val s = Socket()
                s.connect(InetSocketAddress(host, port), 3000)
                s.tcpNoDelay = true
                socket = s
                socketAddress = InetSocketAddress(host, port)
                running = true

                val out = s.getOutputStream()
                out.write(intLE(4)) // CMD_START_CAPTURE
                out.write(intLE(format.size))
                out.write(format)
                out.flush()

                val input = DataInputStream(s.getInputStream())
                val cmd = readIntLE(input)
                val id = readIntLE(input)
                if (cmd != 4 || id <= 0) {
                    throw IOException("server rejected the capture stream")
                }
                streamId = id
                seq = 0
                udp = DatagramSocket()
                Log.d(tag, "capture stream $id started")

                // Keep the TCP session open; the server closes it when it stops.
                while (running && input.read() >= 0) {
                    // control bytes are ignored, heartbeats only keep NAT alive
                }
            } catch (e: Exception) {
                if (running) {
                    Log.e(tag, e.stackTraceToString())
                    onError(e.message ?: "capture failed")
                }
            } finally {
                running = false
                streamId = 0
            }
        }
    }

    fun send(pcm: ByteArray) {
        if (!running) {
            return
        }
        val socket = udp ?: return
        val id = streamId
        if (id <= 0) {
            return
        }

        val address = socketAddress ?: return

        synchronized(sendLock) {
            var offset = 0
            while (offset < pcm.size) {
                val size = minOf(MAX_PAYLOAD, pcm.size - offset)
                val buffer = ByteBuffer.allocate(HEADER_SIZE + size).order(ByteOrder.LITTLE_ENDIAN)
                buffer.putInt(id)
                buffer.putInt(seq++)
                buffer.putLong(System.nanoTime())
                buffer.put(pcm, offset, size)
                try {
                    socket.send(DatagramPacket(buffer.array(), buffer.position(), address))
                } catch (e: Exception) {
                    Log.e(tag, "send failed: ${e.message}")
                    return
                }
                offset += size
            }
        }
    }

    @Volatile
    private var socketAddress: InetSocketAddress? = null

    fun stop() {
        running = false
        streamId = 0
        try {
            socket?.close()
        } catch (_: Exception) {
        }
        socket = null
        try {
            udp?.close()
        } catch (_: Exception) {
        }
        udp = null
        worker?.join(1000)
        worker = null
    }

    private fun intLE(value: Int): ByteArray {
        return ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array()
    }

    private fun readIntLE(input: DataInputStream): Int {
        val bytes = ByteArray(4)
        input.readFully(bytes)
        return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).int
    }
}
