# Protocol v3 (symmetric peer)

Since 0.5.0 both ends run the same session state machine. The role
(**listener** / **dialer**) only decides who binds a TCP port and who connects;
after the handshake every end can capture, send, receive and play. There is no
"server" or "client" in the wire protocol anymore, and v1 (commands 1-5, the
4 byte UDP bind packet) is not supported.

One TCP connection per peer carries control. One UDP socket per end carries
audio in both directions. A listener may hold several peers at once; audio it
captures is fanned out to every peer that accepted an outbound stream, while
its playback device is owned by a single inbound stream (first come, others
get `REJECT_BUSY`).

## Handshake and stream lifecycle

```mermaid
sequenceDiagram
    participant A as End A (listener or dialer)
    participant B as End B (the other role)

    Note over A,B: TCP connected (A accepted / B dialed)
    A ->> B: CMD_HELLO {magic, version=3, role, caps, mtu}
    B ->> A: CMD_HELLO {magic, version=3, role, caps, mtu}
    Note over A,B: both write first, then read (no deadlock)
    A ->> B: CMD_HELLO_ACK {version, caps}
    B ->> A: CMD_HELLO_ACK {version, caps}
    Note over A,B: READY

    opt A wants to receive and B can capture
        A ->> B: CMD_STREAM_SETUP {recv_id, udp_port, mtu, client_ip} + AudioFormat (desired)
        B ->> A: CMD_STREAM_ACCEPT {recv_id}
        Note over B: start capture (first outbound stream only)
        B ->> A: CMD_STREAM_START {recv_id} + AudioFormat (actual)
        Note over A: validate, start playback
        loop every captured block
            B -->> A: UDP header + PCM (stream_id = recv_id)
        end
    end

    par heartbeat, both directions
        loop every 3 s
            A ->> B: CMD_HEARTBEAT
            B ->> A: CMD_HEARTBEAT
        end
    end
```

The same exchange runs independently in the opposite direction, so a single
TCP session can carry two audio streams at once (full duplex). Stream ids are
always allocated by the **receiver** of the audio and are unique per end.

Rules:

- Handshake must complete within 5 s or the socket is closed.
- `magic` must be `0x52485341` ("ASHR", little endian) and `version` must be 3;
  on mismatch the end sends `CMD_BYE {reason=1}` and closes.
- After READY, an end sends `CMD_STREAM_SETUP` only if it wants to receive,
  can play, and the peer advertised `CAP_CAPTURE`.
- The receiver of a SETUP answers `ACCEPT` (and then `STREAM_START` once its
  capture format is known) or `REJECT`. Capture starts lazily with the first
  accepted outbound stream and stops when the last one goes away.
- `STREAM_START` is validated by the receiver: id must match its own
  `recv_id`, the playback device must be free, and the format must be
  supported. Windows plays PCM16 only; Android plays float/8/16/24/32 bit
  (24/32 need Android 12+).
- Any inbound message refreshes the peer's liveness clock. No traffic for
  more than 6 s closes the session.
- A dialer reconnects with exponential backoff 1, 2, 4, 8, 15 s; a session
  that stayed up longer than 30 s resets the backoff. A listener keeps
  accepting forever.

## Commands

All integers are little endian. Every message starts with a `uint32` command.

| Value | Name | Payload | Meaning |
|---|---|---|---|
| 0 | CMD_HELLO | hello_body (16 B) | sent by both ends right after connect |
| 1 | CMD_HELLO_ACK | hello_ack_body (8 B) | confirms the peer's HELLO |
| 2 | CMD_STREAM_SETUP | stream_setup_body (16 B) + u32 size + AudioFormat | "send me audio, tag it with this id" |
| 3 | CMD_STREAM_ACCEPT | stream_id_body (4 B) | echo of the receiver's id |
| 4 | CMD_STREAM_REJECT | stream_reject_body (8 B) | refuse a setup or a start |
| 5 | CMD_STREAM_START | stream_id_body + u32 size + AudioFormat | actual capture format, audio follows on UDP |
| 6 | CMD_STREAM_STOP | stream_id_body | stop the stream with this id |
| 7 | CMD_HEARTBEAT | none | liveness, every 3 s from both ends |
| 8 | CMD_BYE | bye_body (4 B) | closing, with a reason |

Wire structs (naturally aligned, little endian):

```
hello_body        { u32 magic; u16 version; u16 role; u32 caps; u32 mtu; }   // 16 B
hello_ack_body    { u16 version; u16 reserved; u32 caps; }                   // 8 B
stream_setup_body { i32 recv_id; u16 udp_port; u16 reserved; u32 mtu; u32 client_ip; } // 16 B
stream_id_body    { i32 stream_id; }                                         // 4 B
stream_reject_body{ i32 stream_id; u32 reason; }                             // 8 B
bye_body          { u32 reason; }                                            // 4 B
```

`AudioFormat` is the unchanged protobuf message from `protos/client.proto`
(encoding, channels, sample_rate), length prefixed with a `uint32`.

Roles: `0 = listener`, `1 = dialer`.

Capability bits (HELLO / HELLO_ACK):

| Bit | Name | Meaning |
|---|---|---|
| 1<<0 | CAP_PLAY | can play received audio |
| 1<<1 | CAP_CAPTURE | can capture and send audio |
| 1<<2 | CAP_ENC_F32 | accepts 32 bit float PCM |
| 1<<3 | CAP_ENC_S8 | accepts 8 bit PCM |
| 1<<4 | CAP_ENC_S16 | accepts 16 bit PCM |
| 1<<5 | CAP_ENC_S24 | accepts 24 bit PCM |
| 1<<6 | CAP_ENC_S32 | accepts 32 bit PCM |

Reject reasons:

| Value | Name | Meaning |
|---|---|---|
| 0 | unspecified | |
| 1 | version | magic/version mismatch |
| 2 | busy | playback device already owned by another stream |
| 3 | unsupported_format | encoding/channels/rate not playable |
| 4 | no_playback | this end cannot play at all |
| 5 | no_capture | capture is disabled on the sender |
| 6 | internal | capture/playback device failed to start |

## UDP datagram

Every datagram carries a 16 byte header in front of raw PCM:

| Offset | Type | Field |
|---|---|---|
| 0 | int32 | stream id (allocated by the receiver of this datagram) |
| 4 | uint32 | sequence number, starts at 0 per stream |
| 8 | uint64 | sender timestamp in nanoseconds (informational) |
| 16 | bytes | PCM data |

A **header-only** datagram (exactly 16 bytes) is a keepalive PING; its seq is
ignored (`0xFFFFFFFF` by convention). Both ends send PINGs every 6 s so NAT /
VPN mappings stay open in both directions. The legacy 4 byte bind packet is
gone.

Addressing:

- The listener binds TCP and UDP on the same host:port (default 65530).
- The dialer binds UDP on an ephemeral port and reports it in its
  `STREAM_SETUP.udp_port`; the peer sends audio to the dialer's TCP source IP
  at that port.
- `STREAM_SETUP.client_ip` carries the IPv4 this end can be reached at (host
  order, 0 when unknown). When the TCP source address is loopback because a
  local proxy terminated the connection, the audio sender pushes UDP at
  `client_ip` instead of the TCP source.
- After sending `STREAM_SETUP` the requester fires four header-only datagrams
  at the peer, 250 ms apart, so a listener that only learns the return
  endpoint after accepting the stream still receives one.
- A receiver follows NAT rebinds: the source address of incoming audio
  datagrams becomes the new return address for that session.

Segmentation: payload per datagram ≤ MTU − 20 (IP) − 8 (UDP) − 16 (header),
rounded down to a multiple of the PCM block align. Default MTU 1280 gives
1236 bytes of PCM per datagram, which fits LAN and common VPN tunnels.

## Multi-peer arbitration

- Downlink (listener → many dialers): each dialer requests its own inbound
  stream with its own id; the listener fans captured blocks out to all of
  them.
- Uplink (many dialers → one listener): the listener's playback device has a
  single owner. The first `STREAM_START` wins; later ones are answered with
  `REJECT {busy}` + `STREAM_STOP` without disturbing their downlink.
- When the playback owner disconnects the device becomes free again; a peer
  can request a new inbound stream at any time (the Android app re-requests
  automatically from the remaining peers).