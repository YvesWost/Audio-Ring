#include "audio_manager.hpp"

audio_manager::audio_manager()
{
    _format = std::make_unique<AudioFormat>();
}

audio_manager::~audio_manager() = default;

void audio_manager::start_loopback_recording(std::shared_ptr<network_manager> network_manager, const capture_config& config)
{
    _stopped = false;
    _record_thread = std::thread([network_manager = network_manager, config = config, self = shared_from_this()] {
        self->do_loopback_recording(network_manager, config);
    });
}

void audio_manager::stop()
{
    _stopped = true;
    if (_record_thread.joinable()) {
        _record_thread.join();
    }
    stop_playback();
}

std::string audio_manager::get_format_binary()
{
    return _format->SerializeAsString();
}

void audio_manager::set_playback_config(const playback_config& config)
{
    std::lock_guard lk(_playback_mutex);
    _playback_config = config;
}

void audio_manager::start_playback(int sample_rate, int channels)
{
    std::lock_guard lk(_playback_mutex);
    if (!_playback) {
        _playback = make_playback_sink();
    }
    _playback->start(_playback_config.endpoint_id, sample_rate, channels);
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
    if (_playback) {
        _playback->push(data, size);
    }
}

bool audio_manager::is_playback_running() const
{
    std::lock_guard lk(_playback_mutex);
    return _playback && _playback->is_running();
}
