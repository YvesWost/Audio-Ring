#include "audio_manager.hpp"
#include "network_manager.hpp"
#include "sound_meter.hpp"

#include <chrono>
#include <cstring>
#include <stdexcept>
#include <vector>

#include <spdlog/spdlog.h>

audio_manager::audio_manager()
{
    _format = std::make_unique<AudioFormat>();
}

audio_manager::~audio_manager() = default;

void audio_manager::start_capture(std::shared_ptr<network_manager> network_manager, const capture_config& config)
{
    if (_record_thread.joinable()) {
        return; // already capturing; one capture feeds every send stream
    }
    _stopped = false;
    _format_ready = false;
    sound_meter::instance().capture().reset();
    if (config.source == source_t::tone) {
        _record_thread = std::thread([network_manager = network_manager, self = shared_from_this()] {
            self->do_tone_capture(network_manager);
        });
    } else {
        _record_thread = std::thread([network_manager = network_manager, config = config, self = shared_from_this()] {
            self->do_loopback_recording(network_manager, config);
        });
    }
}

void audio_manager::stop_capture()
{
    _stopped = true;
    request_capture_stop();
    if (_record_thread.joinable()) {
        _record_thread.join();
    }
    _format_ready = false;
}

bool audio_manager::is_capture_running() const
{
    return _record_thread.joinable();
}

void audio_manager::stop()
{
    stop_capture();
    stop_playback();
    std::lock_guard lk(_playback_mutex);
    if (_recv_dump.is_open()) {
        _recv_dump.close();
    }
}

void audio_manager::publish_capture_format()
{
    _format_ready = true;
}

bool audio_manager::get_capture_format(AudioFormat& out)
{
    if (!_format_ready) {
        return false;
    }
    out = *_format;
    return out.encoding() != AudioFormat::ENCODING_INVALID && out.sample_rate() > 0 && out.channels() > 0;
}

// Deterministic PCM16 stereo 48 kHz pattern for headless tests: each frame
// carries an incrementing 16 bit counter on both channels.
void audio_manager::do_tone_capture(std::shared_ptr<network_manager> network_manager)
{
    spdlog::info("tone capture: PCM16 48000 Hz stereo test pattern");
    _format->set_encoding(AudioFormat::ENCODING_PCM_16BIT);
    _format->set_channels(2);
    _format->set_sample_rate(48000);
    publish_capture_format();

    constexpr int frames_per_block = 480; // 10 ms
    constexpr int block_align = 4;        // s16 stereo
    std::vector<int16_t> block(frames_per_block * 2);
    uint16_t counter = 0;

    auto next = std::chrono::steady_clock::now();
    while (!_stopped) {
        for (int i = 0; i < frames_per_block; ++i) {
            auto v = (int16_t)counter++;
            block[i * 2] = v;
            block[i * 2 + 1] = v;
        }
        network_manager->send_audio_to_peers((const char*)block.data(), block.size() * sizeof(int16_t), block_align);
        next += std::chrono::milliseconds(10);
        std::this_thread::sleep_until(next);
    }
    spdlog::info("tone capture stopped");
}

std::string audio_manager::get_format_binary()
{
    return _format->SerializeAsString();
}

bool audio_manager::can_play()
{
    return playback_supported();
}

void audio_manager::set_recv_dump_path(const std::string& path)
{
    std::lock_guard lk(_playback_mutex);
    if (path.empty()) {
        if (_recv_dump.is_open()) {
            _recv_dump.close();
        }
        return;
    }
    _recv_dump.open(path, std::ios::binary | std::ios::trunc);
    if (!_recv_dump.is_open()) {
        spdlog::error("cannot open recv dump file: {}", path);
    } else {
        spdlog::info("dumping received PCM to {}", path);
    }
}

void audio_manager::set_playback_config(const playback_config& config)
{
    std::lock_guard lk(_playback_mutex);
    _playback_config = config;
}

std::string audio_manager::playback_endpoint_id() const
{
    std::lock_guard lk(_playback_mutex);
    return _playback_config.endpoint_id;
}

void audio_manager::start_playback(int sample_rate, int channels)
{
    std::lock_guard lk(_playback_mutex);
    std::string endpoint_id = _playback_config.endpoint_id;
    if (endpoint_id == "virtual-mic") {
        endpoint_id = find_virtual_mic_endpoint();
        if (endpoint_id.empty()) {
            throw std::runtime_error(
                "no virtual audio cable found; install one (e.g. VB-CABLE from vb-audio.com/cable) "
                "so received audio can be routed into a microphone input");
        }
        spdlog::info("virtual-mic resolved to render endpoint {}", endpoint_id);
    }
    if (!_playback) {
        _playback = make_playback_sink();
    }
    _playback->start(endpoint_id, sample_rate, channels);
    _playback_rate = sample_rate;
    _playback_channels = channels;
    sound_meter::instance().playback().reset();
}

void audio_manager::stop_playback()
{
    std::lock_guard lk(_playback_mutex);
    if (_playback) {
        _playback->stop();
    }
}

void audio_manager::push_playback_audio(const void* data, size_t size)
{
    std::lock_guard lk(_playback_mutex);
    if (_recv_dump.is_open()) {
        _recv_dump.write((const char*)data, size);
    }
    // Inbound streams are PCM16 only (enforced by network_manager).
    if (sound_meter::instance().enabled() && _playback_rate > 0 && _playback_channels > 0) {
        sound_meter::instance().playback().feed(data, size, sound_meter::enc_s16, _playback_channels, _playback_rate);
    }
    if (_playback) {
        _playback->push(data, size);
    }
}

bool audio_manager::is_playback_running() const
{
    std::lock_guard lk(_playback_mutex);
    return _playback && _playback->is_running();
}