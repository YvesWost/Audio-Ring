/*
   Audio Share - symmetric peer protocol v2.

   Both ends run the same session state machine. The role (listener/dialer)
   only decides who binds and who connects; after the handshake every end can
   capture, send, receive and play. Stream ids are allocated by the receiver.
*/
#ifndef AUDIO_SHARE_PROTOCOL_HPP
#define AUDIO_SHARE_PROTOCOL_HPP

#include <cstdint>

namespace audio_share {

// Every UDP datagram carries this 16 byte header in front of raw PCM data.
// stream_id is the id the *receiving* end allocated in CMD_STREAM_SETUP.
// A header-only datagram (no payload) is a keepalive PING; its seq is ignored.
struct udp_header {
    int32_t stream_id;
    uint32_t seq;
    uint64_t timestamp_ns;
};

static_assert(sizeof(udp_header) == 16, "udp_header must stay 16 bytes");

constexpr uint32_t proto_magic = 0x52485341; // "ASHR" little endian
// v3 widened stream_setup_body from 12 to 16 bytes (client_ip). The length
// change makes v2 and v3 setup frames mutually unintelligible, so the version
// must differ: v2 peers are rejected at HELLO instead of desyncing mid-frame.
constexpr uint16_t proto_version = 3;

constexpr uint16_t role_listener = 0;
constexpr uint16_t role_dialer = 1;

// Capability bits exchanged in HELLO.
constexpr uint32_t cap_play = 1u << 0;    // can play received audio
constexpr uint32_t cap_capture = 1u << 1; // can capture and send audio
constexpr uint32_t cap_enc_f32 = 1u << 2;
constexpr uint32_t cap_enc_s8 = 1u << 3;
constexpr uint32_t cap_enc_s16 = 1u << 4;
constexpr uint32_t cap_enc_s24 = 1u << 5;
constexpr uint32_t cap_enc_s32 = 1u << 6;

enum class cmd_t : uint32_t {
    cmd_hello = 0,          // hello_body, sent by both ends right after connect
    cmd_hello_ack = 1,      // hello_ack_body
    cmd_stream_setup = 2,   // stream_setup_body + u32 size + AudioFormat proto (desired)
    cmd_stream_accept = 3,  // stream_id_body (echo of the receiver's id)
    cmd_stream_reject = 4,  // stream_reject_body
    cmd_stream_start = 5,   // stream_id_body + u32 size + AudioFormat proto (actual)
    cmd_stream_stop = 6,    // stream_id_body
    cmd_heartbeat = 7,      // no payload, both ends send every 3 s
    cmd_bye = 8,            // bye_body
};

enum reject_reason : uint32_t {
    reject_unspecified = 0,
    reject_version = 1,
    reject_busy = 2,            // playback device already owned by another stream
    reject_unsupported_format = 3,
    reject_no_playback = 4,     // receiver cannot play at all
    reject_no_capture = 5,      // sender has capture disabled
    reject_internal = 6,        // capture device failed to start etc.
};

// All wire structs are naturally aligned, little endian on supported targets.
struct hello_body {
    uint32_t magic;
    uint16_t version;
    uint16_t role;
    uint32_t caps;
    uint32_t mtu;
};
static_assert(sizeof(hello_body) == 16);

struct hello_ack_body {
    uint16_t version;
    uint16_t reserved;
    uint32_t caps;
};
static_assert(sizeof(hello_ack_body) == 8);

struct stream_setup_body {
    int32_t recv_id;   // allocated by the sender of this message (the receiver of audio)
    uint16_t udp_port; // UDP port this end listens on
    uint16_t reserved;
    uint32_t mtu;      // path MTU of this end (informational)
    // IPv4 this end can be reached at, host order, 0 when unknown. Needed when
    // the TCP peer address is a local proxy (loopback); the audio sender must
    // know where to push UDP.
    uint32_t client_ip;
};
static_assert(sizeof(stream_setup_body) == 16);

struct stream_id_body {
    int32_t stream_id;
};

struct stream_reject_body {
    int32_t stream_id;
    uint32_t reason;
};

struct bye_body {
    uint32_t reason;
};

} // namespace audio_share

#endif // AUDIO_SHARE_PROTOCOL_HPP