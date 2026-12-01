# Protocol

Audio Share uses one TCP connection for control and one UDP socket per direction for audio.
The protocol is duplex: the PC can stream its audio to the phone (downlink) while the phone
streams its microphone or internal audio to the PC (uplink) in a separate session.

```mermaid
sequenceDiagram
    participant Phone as Phone (TCP client)
    participant Server as PC (TCP server)
    participant PhoneUdp as Phone (UDP)
    participant ServerUdp as PC (UDP)

    Phone ->> Server: TCP connect
    Phone ->> Server: CMD_GET_FORMAT
    Server -->> Phone: AudioFormat (downlink)
    Phone ->> Server: CMD_START_PLAY
    Server -->> Phone: downlink stream id

    opt phone -> PC
        Phone ->> Server: CMD_START_CAPTURE + AudioFormat (uplink)
        Server -->> Phone: uplink stream id
        PhoneUdp ->> ServerUdp: header + PCM
    end

    PhoneUdp ->> ServerUdp: downlink id (bind, 4 bytes)
    loop every captured block
        ServerUdp -->> PhoneUdp: header + PCM
    end

    par heartbeat
        loop every 3 s
            Server ->> Phone: CMD_HEARTBEAT
            Phone -->> Server: CMD_HEARTBEAT
        end
    end
```

## Commands

| Value | Name | Payload | Response |
|---|---|---|---|
| 1 | CMD_GET_FORMAT | none | cmd, uint32 size, AudioFormat (downlink) |
| 2 | CMD_START_PLAY | none | cmd, int32 downlink id |
| 3 | CMD_HEARTBEAT | none | cmd (echo) |
| 4 | CMD_START_CAPTURE | uint32 size, AudioFormat (uplink) | cmd, int32 uplink id (0 = rejected) |
| 5 | CMD_STOP_CAPTURE | none | none |

All integers are little endian. The uplink format must be `ENCODING_PCM_16BIT`, 2 channels,
8000-192000 Hz; the Android app always sends 48000 Hz. Only one client can send audio at a
time. The uplink is normally carried by a second TCP connection, so the playback session is
not affected when the phone starts or stops sending.

## UDP datagram

Every audio datagram carries a 16 byte header in front of the PCM payload:

| Offset | Type | Field |
|---|---|---|
| 0 | int32 | stream id (downlink or uplink id) |
| 4 | uint32 | sequence number, starts at 0 per stream |
| 8 | uint64 | sender timestamp in nanoseconds (informational) |
| 16 | bytes | PCM data |

A 4 byte datagram that only contains the id is the legacy bind message; the server learns the
client's UDP address from it and starts pushing the downlink stream.

The sender keeps each datagram within the configured path MTU. With the default MTU 1280 the
PCM payload is at most 1252 bytes. The Android app caps uplink datagrams at 1200 bytes of PCM
(plus the 16 byte header) so they also fit smaller tunnel MTUs.
