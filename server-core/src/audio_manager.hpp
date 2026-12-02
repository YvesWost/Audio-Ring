/*
   Copyright 2022-2024 mkckr0 <https://github.com/mkckr0>

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

       http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License.
*/

#ifndef BASIC_AUDIO_MANAGER_HPP
#define BASIC_AUDIO_MANAGER_HPP

#ifdef linux
#include "linux/audio_manager_impl.hpp"
#endif

#ifdef _WINDOWS
#include "win32/audio_manager_impl.hpp"
#endif

#include <memory>
#include <mutex>
#include <sstream>
#include <thread>
#include <atomic>
#include <fstream>

#include "playback_sink.hpp"

#include "client.pb.h"

class network_manager;

class audio_manager : private detail::audio_manager_impl, public std::enable_shared_from_this<audio_manager> {
public:
    using endpoint_list_t = std::vector<std::pair<std::string, std::string>>;
    using AudioFormat = io::github::mkckr0::audio_share_app::pb::AudioFormat;

    enum class encoding_t {
        encoding_default = 0,
        encoding_invalid = 1,
        encoding_f32 = 2,
        encoding_s8 = 3,
        encoding_s16 = 4,
        encoding_s24 = 5,
        encoding_s32 = 6,
    };

    friend std::istream& operator>>(std::istream& is, encoding_t& e) {
        std::string s;
        is >> s;
        if (s == "default") {
            e = encoding_t::encoding_default;
        } else if (s == "f32") {
            e = encoding_t::encoding_f32;
        } else if (s == "s8") {
            e = encoding_t::encoding_s8;
        } else if (s == "s16") {
            e = encoding_t::encoding_s16;
        } else if (s == "s24") {
            e = encoding_t::encoding_s24;
        } else if (s == "s32") {
            e = encoding_t::encoding_s32;
        } else {
            e = encoding_t::encoding_invalid;
        }
        return is;
    }

    enum class source_t {
        loopback, // render endpoint captured in loopback mode (system audio)
        device,   // recording endpoint (microphone, line in, ...)
        tone,     // deterministic test pattern, no audio device needed
    };

    struct capture_config {
        source_t source = source_t::loopback;
        std::string endpoint_id;
        encoding_t encoding = encoding_t::encoding_default;
        int channels = 0;
        int sample_rate = 0;
    };

    // "capture:<id>" endpoint ids select a recording device; keep the helper
    // so UI lists and the CLI can share one convention.
    static source_t source_from_endpoint_id(const std::string& id) {
        return id.rfind("capture:", 0) == 0 ? source_t::device : source_t::loopback;
    }

    audio_manager();
    ~audio_manager();

    // Capture is started when the first send stream is accepted and stopped
    // when the last one goes away; it is restartable.
    void start_capture(std::shared_ptr<network_manager> network_manager, const capture_config& config);
    void stop_capture();
    bool is_capture_running() const;
    void stop();
    void do_loopback_recording(std::shared_ptr<network_manager> network_manager, const capture_config& config);
    void do_loopback_recording_inner(std::shared_ptr<network_manager> network_manager, const capture_config& config);
    void do_tone_capture(std::shared_ptr<network_manager> network_manager);

    // The capture thread publishes the *actual* device format once the stream
    // is initialized; senders must wait for it before announcing STREAM_START.
    void publish_capture_format();
    bool get_capture_format(AudioFormat& out);

    std::string get_format_binary();

    endpoint_list_t get_endpoint_list();

    std::string get_default_endpoint();

    // Playback direction (peer -> this device).
    struct playback_config {
        // Empty or "default" means the default device. The special id
        // "virtual-mic" resolves to an installed virtual audio cable's render
        // input (VB-CABLE "CABLE Input", VoiceMeeter, VAC ...); audio written
        // there comes back out of the cable's recording endpoint, so other
        // applications see the peer's stream as a microphone.
        std::string endpoint_id;
    };
    void set_playback_config(const playback_config& config);
    std::string playback_endpoint_id() const;

    // Render endpoint id of the first installed virtual audio cable, or an
    // empty string when none is present. Windows only; Linux returns empty.
    static std::string find_virtual_mic_endpoint();
    void start_playback(int sample_rate, int channels);
    void stop_playback();
    void push_playback_audio(const void* data, size_t size);
    bool is_playback_running() const;

    // Whether this build can play received audio at all (Linux sink is a stub).
    static bool can_play();

    // Diagnostics: append every received PCM block to a raw file.
    void set_recv_dump_path(const std::string& path);

private:
    std::thread _record_thread;
    std::atomic_bool _stopped;
    std::shared_ptr<AudioFormat> _format;
    std::atomic_bool _format_ready { false };

    playback_config _playback_config;
    std::unique_ptr<playback_sink> _playback;
    int _playback_rate = 0;
    int _playback_channels = 0;
    mutable std::mutex _playback_mutex;
    std::ofstream _recv_dump;
};

#endif // !BASIC_AUDIO_MANAGER_HPP