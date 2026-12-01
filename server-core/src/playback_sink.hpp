/*
   Audio Share - playback sink interface (server receives audio from clients).
*/
#ifndef AUDIO_SHARE_PLAYBACK_SINK_HPP
#define AUDIO_SHARE_PLAYBACK_SINK_HPP

#include <cstddef>
#include <cstdint>
#include <memory>
#include <string>

class playback_sink {
public:
    virtual ~playback_sink() = default;

    // Start rendering PCM signed 16-bit little endian, stereo, at sample_rate.
    // Throws std::runtime_error when the device or format cannot be opened.
    virtual void start(const std::string& endpoint_id, int sample_rate, int channels) = 0;
    virtual void stop() = 0;

    // Push one block of PCM data. Called from the network thread, must not block
    // for long. Extra data is dropped when the jitter queue runs too deep.
    virtual void push(const void* data, size_t size) = 0;

    virtual bool is_running() const = 0;
};

std::unique_ptr<playback_sink> make_playback_sink();

// Whether this platform has a working playback sink (Linux is a stub).
bool playback_supported();

#endif // AUDIO_SHARE_PLAYBACK_SINK_HPP
