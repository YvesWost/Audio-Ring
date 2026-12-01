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

import io.github.mkckr0.audio_share_app.pb.Client.AudioFormat
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.core.build
import io.ktor.utils.io.readByteArray
import io.ktor.utils.io.readPacket
import io.ktor.utils.io.writePacket
import kotlinx.io.Buffer
import kotlinx.io.readIntLe
import kotlinx.io.write
import kotlinx.io.writeIntLe
import kotlinx.io.writeShortLe
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Wire helpers for protocol v2. All structs are naturally aligned little
 * endian, mirroring server-core/src/protocol.hpp. Commands are plain ints so
 * an unknown value can never crash an enum lookup.
 */

suspend fun ByteWriteChannel.writeMessage(block: Buffer.() -> Unit) {
    writePacket(Buffer().apply(block).build())
    flush()
}

suspend fun ByteWriteChannel.writeCmd(cmd: Int) {
    writeMessage { writeIntLe(cmd) }
}

suspend fun ByteReadChannel.readByteBuffer(count: Int): ByteBuffer {
    return ByteBuffer.wrap(readByteArray(count)).order(ByteOrder.LITTLE_ENDIAN)
}

suspend fun ByteReadChannel.readIntLE(): Int {
    return readPacket(Int.SIZE_BYTES).readIntLe()
}

suspend fun ByteReadChannel.readCmd(): Int {
    return readIntLE()
}

suspend fun ByteReadChannel.readAudioFormat(): AudioFormat? {
    val size = readIntLE()
    if (size < 0 || size > 4096) {
        throw IllegalArgumentException("bad format size $size")
    }
    return AudioFormat.parseFrom(readByteBuffer(size))
}

// hello_body { u32 magic, u16 version, u16 role, u32 caps, u32 mtu } = 16 B
suspend fun ByteWriteChannel.writeHello(role: Int, caps: Int, mtu: Int) {
    writeMessage {
        writeIntLe(PeerProtocol.CMD_HELLO)
        writeIntLe(PeerProtocol.MAGIC)
        writeShortLe(PeerProtocol.VERSION.toShort())
        writeShortLe(role.toShort())
        writeIntLe(caps)
        writeIntLe(mtu)
    }
}

suspend fun ByteReadChannel.readHello(): HelloBody {
    val b = readByteBuffer(16)
    return HelloBody(b.int, b.short.toInt() and 0xFFFF, b.short.toInt() and 0xFFFF, b.int, b.int)
}

// hello_ack_body { u16 version, u16 reserved, u32 caps } = 8 B
suspend fun ByteWriteChannel.writeHelloAck(caps: Int) {
    writeMessage {
        writeIntLe(PeerProtocol.CMD_HELLO_ACK)
        writeShortLe(PeerProtocol.VERSION.toShort())
        writeShortLe(0)
        writeIntLe(caps)
    }
}

suspend fun ByteReadChannel.readHelloAck(): HelloAckBody {
    val b = readByteBuffer(8)
    return HelloAckBody(b.short.toInt() and 0xFFFF, b.int)
}

// stream_setup_body { i32 recv_id, u16 udp_port, u16 reserved, u32 mtu, u32 client_ip } = 16 B
// followed by u32 size + AudioFormat proto (desired format).
// client_ip is host order IPv4, 0 when unknown. It lets the peer push UDP at
// the address we advertised even when our TCP source looks like loopback.
suspend fun ByteWriteChannel.writeStreamSetup(
    recvId: Int,
    udpPort: Int,
    mtu: Int,
    clientIp: Int,
    format: AudioFormat
) {
    val blob = format.toByteArray()
    writeMessage {
        writeIntLe(PeerProtocol.CMD_STREAM_SETUP)
        writeIntLe(recvId)
        writeShortLe(udpPort.toShort())
        writeShortLe(0)
        writeIntLe(mtu)
        writeIntLe(clientIp)
        writeIntLe(blob.size)
        write(blob)
    }
}

suspend fun ByteReadChannel.readStreamSetupBody(): StreamSetupBody {
    val b = readByteBuffer(16)
    return StreamSetupBody(
        b.getInt(0),
        b.getShort(4).toInt() and 0xFFFF,
        b.getInt(8),
        b.getInt(12)
    )
}

// stream_id_body { i32 stream_id } = 4 B
suspend fun ByteWriteChannel.writeStreamId(cmd: Int, streamId: Int) {
    writeMessage {
        writeIntLe(cmd)
        writeIntLe(streamId)
    }
}

// stream_reject_body { i32 stream_id, u32 reason } = 8 B
suspend fun ByteWriteChannel.writeStreamReject(streamId: Int, reason: Int) {
    writeMessage {
        writeIntLe(PeerProtocol.CMD_STREAM_REJECT)
        writeIntLe(streamId)
        writeIntLe(reason)
    }
}

suspend fun ByteReadChannel.readStreamReject(): StreamRejectBody {
    val b = readByteBuffer(8)
    return StreamRejectBody(b.int, b.int)
}

// stream_start: stream_id_body + u32 size + AudioFormat proto (actual format)
suspend fun ByteWriteChannel.writeStreamStart(streamId: Int, format: AudioFormat) {
    val blob = format.toByteArray()
    writeMessage {
        writeIntLe(PeerProtocol.CMD_STREAM_START)
        writeIntLe(streamId)
        writeIntLe(blob.size)
        write(blob)
    }
}

// bye_body { u32 reason } = 4 B
suspend fun ByteWriteChannel.writeBye(reason: Int) {
    writeMessage {
        writeIntLe(PeerProtocol.CMD_BYE)
        writeIntLe(reason)
    }
}