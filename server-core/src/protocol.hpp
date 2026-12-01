/*
   Audio Share - duplex extension
   UDP datagram header shared by server and Android client.
*/
#ifndef AUDIO_SHARE_PROTOCOL_HPP
#define AUDIO_SHARE_PROTOCOL_HPP

#include <cstdint>

namespace audio_share {

// Every UDP datagram carries this 16 byte header in front of raw PCM data.
// stream_id identifies the direction/stream: downlink uses the id returned by
// CMD_START_PLAY, uplink uses the id returned by CMD_START_CAPTURE.
struct udp_header {
    int32_t stream_id;
    uint32_t seq;
    uint64_t timestamp_ns;
};

static_assert(sizeof(udp_header) == 16, "udp_header must stay 16 bytes");

constexpr int32_t cmd_none = 0;
constexpr int32_t cmd_get_format = 1;
constexpr int32_t cmd_start_play = 2;
constexpr int32_t cmd_heartbeat = 3;
constexpr int32_t cmd_start_capture = 4;
constexpr int32_t cmd_stop_capture = 5;

} // namespace audio_share

#endif // AUDIO_SHARE_PROTOCOL_HPP
