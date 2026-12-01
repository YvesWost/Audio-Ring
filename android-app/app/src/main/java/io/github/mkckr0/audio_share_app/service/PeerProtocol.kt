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

/**
 * Symmetric peer protocol v2. Must stay in sync with server-core/src/protocol.hpp.
 *
 * The role (listener/dialer) only decides who binds and who connects; after the
 * handshake every end can capture, send, receive and play. Stream ids are
 * allocated by the receiver of the audio.
 */
object PeerProtocol {
    const val MAGIC = 0x52485341.toInt() // "ASHR" little endian
    // v3 widened stream_setup_body from 12 to 16 bytes (client_ip). Both sides
    // must agree on the frame layout, so the version is part of the handshake.
    const val VERSION = 3

    const val ROLE_LISTENER = 0
    const val ROLE_DIALER = 1

    const val CMD_HELLO = 0          // hello_body, both ends write first then read
    const val CMD_HELLO_ACK = 1      // hello_ack_body
    const val CMD_STREAM_SETUP = 2   // stream_setup_body + u32 size + AudioFormat (desired)
    const val CMD_STREAM_ACCEPT = 3  // stream_id_body
    const val CMD_STREAM_REJECT = 4  // stream_reject_body
    const val CMD_STREAM_START = 5   // stream_id_body + u32 size + AudioFormat (actual)
    const val CMD_STREAM_STOP = 6    // stream_id_body
    const val CMD_HEARTBEAT = 7      // no payload, every 3 s
    const val CMD_BYE = 8            // bye_body

    const val CAP_PLAY = 1 shl 0
    const val CAP_CAPTURE = 1 shl 1
    const val CAP_ENC_F32 = 1 shl 2
    const val CAP_ENC_S8 = 1 shl 3
    const val CAP_ENC_S16 = 1 shl 4
    const val CAP_ENC_S24 = 1 shl 5
    const val CAP_ENC_S32 = 1 shl 6

    const val REJECT_UNSPECIFIED = 0
    const val REJECT_VERSION = 1
    const val REJECT_BUSY = 2
    const val REJECT_UNSUPPORTED_FORMAT = 3
    const val REJECT_NO_PLAYBACK = 4
    const val REJECT_NO_CAPTURE = 5
    const val REJECT_INTERNAL = 6

    const val UDP_HEADER_SIZE = 16
    const val DEFAULT_MTU = 1280

    // 1280 - 20 (IP) - 8 (UDP) - 16 (header), kept a multiple of the 4 byte
    // block align of stereo PCM16.
    const val MAX_PAYLOAD = 1236

    const val PING_SEQ = -1 // 0xFFFFFFFF, header-only keepalive datagram

    const val HEARTBEAT_INTERVAL_MS = 3000L
    const val HEARTBEAT_TIMEOUT_MS = 6000L
    const val HANDSHAKE_TIMEOUT_MS = 5000L
}

data class HelloBody(val magic: Int, val version: Int, val role: Int, val caps: Int, val mtu: Int)
data class HelloAckBody(val version: Int, val caps: Int)
data class StreamSetupBody(val recvId: Int, val udpPort: Int, val mtu: Int, val clientIp: Int)
data class StreamRejectBody(val streamId: Int, val reason: Int)