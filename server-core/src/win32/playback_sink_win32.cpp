/*
   Audio Share - WASAPI playback sink (phone -> PC direction).
   Renders PCM signed 16-bit stereo into the selected render endpoint.
*/
#include "playback_sink.hpp"

#ifdef _WINDOWS

#include <windows.h>
#include <mmdeviceapi.h>
#include <audioclient.h>
#include <wrl/client.h>
#include <spdlog/spdlog.h>

#include <atomic>
#include <chrono>
#include <cstring>
#include <deque>
#include <future>
#include <mutex>
#include <stdexcept>
#include <thread>
#include <vector>

namespace {

using Microsoft::WRL::ComPtr;

std::wstring utf8_to_wchars(const std::string& src) {
    if (src.empty()) {
        return {};
    }
    int size = MultiByteToWideChar(CP_UTF8, 0, src.c_str(), (int)src.size(), nullptr, 0);
    std::wstring dst(size, L'\0');
    MultiByteToWideChar(CP_UTF8, 0, src.c_str(), (int)src.size(), dst.data(), size);
    return dst;
}

void throw_hresult(HRESULT hr, const char* what) {
    char buf[256];
    snprintf(buf, sizeof(buf), "%s failed, hr=0x%08lx", what, (unsigned long)hr);
    throw std::runtime_error(buf);
}

class wasapi_playback_sink final : public playback_sink {
public:
    ~wasapi_playback_sink() override { stop(); }

    void start(const std::string& endpoint_id, int sample_rate, int channels) override {
        stop();

        std::lock_guard lk(_mutex);
        _endpoint_id = endpoint_id;
        _sample_rate = sample_rate;
        _channels = channels;
        _stop = false;
        _queue.clear();
        _queued_bytes = 0;
        _running = false;

        // Diagnostics: "null" accepts and discards audio without opening a
        // device, so headless tests do not blast noise out of the speakers.
        if (endpoint_id == "null") {
            _running = true;
            spdlog::info("playback started on null sink: {} Hz, {} ch", sample_rate, channels);
            return;
        }

        std::promise<std::string> ready;
        auto fut = ready.get_future();
        _thread = std::thread([this, ready = std::move(ready)]() mutable {
            std::atomic_bool notified{false};
            std::string error;
            try {
                render_loop([&] {
                    notified = true;
                    ready.set_value("");
                });
            } catch (const std::exception& e) {
                error = e.what();
            }
            if (!notified) {
                ready.set_value(error.empty() ? "playback stopped before start" : error);
            }
        });

        auto error = fut.get();
        if (!error.empty()) {
            _stop = true;
            if (_thread.joinable()) {
                _thread.join();
            }
            throw std::runtime_error(error);
        }
        _running = true;
    }

    void stop() override {
        _stop = true;
        if (_thread.joinable()) {
            _thread.join();
        }
        {
            std::lock_guard lk(_mutex);
            _queue.clear();
            _queued_bytes = 0;
        }
        _running = false;
    }

    void push(const void* data, size_t size) override {
        if (!_running || size == 0) {
            return;
        }
        std::lock_guard lk(_mutex);
        const size_t block = (size_t)_channels * 2;
        if (size % block != 0) {
            return;
        }
        const size_t max_bytes = (size_t)_sample_rate * block / 2; // 500 ms
        _queue.emplace_back((const uint8_t*)data, (const uint8_t*)data + size);
        _queued_bytes += size;
        while (_queued_bytes > max_bytes && !_queue.empty()) {
            _queued_bytes -= _queue.front().size();
            _queue.pop_front();
        }
    }

    bool is_running() const override { return _running; }

private:
    template <typename Notify>
    void render_loop(Notify notify) {
        HRESULT hr = CoInitializeEx(nullptr, COINIT_MULTITHREADED);
        if (FAILED(hr)) {
            throw_hresult(hr, "CoInitializeEx");
        }

        struct com_uninit {
            ~com_uninit() { CoUninitialize(); }
        } uninit;

        ComPtr<IMMDeviceEnumerator> enumerator;
        hr = CoCreateInstance(__uuidof(MMDeviceEnumerator), nullptr, CLSCTX_ALL,
                              IID_PPV_ARGS(&enumerator));
        if (FAILED(hr)) {
            throw_hresult(hr, "CoCreateInstance(MMDeviceEnumerator)");
        }

        ComPtr<IMMDevice> device;
        if (_endpoint_id.empty() || _endpoint_id == "default") {
            hr = enumerator->GetDefaultAudioEndpoint(eRender, eConsole, &device);
        } else {
            hr = enumerator->GetDevice(utf8_to_wchars(_endpoint_id).c_str(), &device);
        }
        if (FAILED(hr)) {
            throw_hresult(hr, "open render endpoint");
        }

        ComPtr<IAudioClient> client;
        hr = device->Activate(__uuidof(IAudioClient), CLSCTX_ALL, nullptr, (void**)&client);
        if (FAILED(hr)) {
            throw_hresult(hr, "Activate(IAudioClient)");
        }

        WAVEFORMATEX format{};
        format.wFormatTag = WAVE_FORMAT_PCM;
        format.nChannels = (WORD)_channels;
        format.nSamplesPerSec = (DWORD)_sample_rate;
        format.wBitsPerSample = 16;
        format.nBlockAlign = (WORD)(_channels * 2);
        format.nAvgBytesPerSec = format.nSamplesPerSec * format.nBlockAlign;

        hr = client->Initialize(AUDCLNT_SHAREMODE_SHARED,
                                AUDCLNT_STREAMFLAGS_AUTOCONVERTPCM |
                                    AUDCLNT_STREAMFLAGS_SRC_DEFAULT_QUALITY,
                                500000, 0, &format, nullptr);
        if (FAILED(hr)) {
            throw_hresult(hr, "IAudioClient::Initialize");
        }

        UINT32 buffer_frames = 0;
        hr = client->GetBufferSize(&buffer_frames);
        if (FAILED(hr)) {
            throw_hresult(hr, "GetBufferSize");
        }

        ComPtr<IAudioRenderClient> render;
        hr = client->GetService(IID_PPV_ARGS(&render));
        if (FAILED(hr)) {
            throw_hresult(hr, "GetService(IAudioRenderClient)");
        }

        hr = client->Start();
        if (FAILED(hr)) {
            throw_hresult(hr, "IAudioClient::Start");
        }

        spdlog::info("playback started: {} Hz, {} ch, buffer {} frames", _sample_rate, _channels, buffer_frames);
        notify();

        const size_t block = (size_t)_channels * 2;
        while (!_stop) {
            UINT32 padding = 0;
            hr = client->GetCurrentPadding(&padding);
            if (FAILED(hr)) {
                spdlog::error("GetCurrentPadding failed: 0x{:08x}", (unsigned long)hr);
                break;
            }

            UINT32 avail = buffer_frames - padding;
            if (avail == 0) {
                std::this_thread::sleep_for(std::chrono::milliseconds(5));
                continue;
            }

            BYTE* buffer = nullptr;
            hr = render->GetBuffer(avail, &buffer);
            if (FAILED(hr)) {
                spdlog::error("GetBuffer failed: 0x{:08x}", (unsigned long)hr);
                break;
            }

            size_t filled = 0;
            {
                std::lock_guard lk(_mutex);
                while (filled < (size_t)avail * block && !_queue.empty()) {
                    auto& front = _queue.front();
                    size_t need = (size_t)avail * block - filled;
                    size_t take = front.size() < need ? front.size() : need;
                    memcpy(buffer + filled, front.data(), take);
                    filled += take;
                    if (take == front.size()) {
                        _queued_bytes -= front.size();
                        _queue.pop_front();
                    } else {
                        front.erase(front.begin(), front.begin() + take);
                        _queued_bytes -= take;
                    }
                }
            }
            if (filled < (size_t)avail * block) {
                memset(buffer + filled, 0, (size_t)avail * block - filled);
            }

            hr = render->ReleaseBuffer(avail, 0);
            if (FAILED(hr)) {
                spdlog::error("ReleaseBuffer failed: 0x{:08x}", (unsigned long)hr);
                break;
            }

            std::this_thread::sleep_for(std::chrono::milliseconds(5));
        }

        client->Stop();
        spdlog::info("playback stopped");
    }

    std::mutex _mutex;
    std::deque<std::vector<uint8_t>> _queue;
    size_t _queued_bytes = 0;
    std::string _endpoint_id;
    int _sample_rate = 48000;
    int _channels = 2;
    std::atomic_bool _stop{false};
    std::atomic_bool _running{false};
    std::thread _thread;
};

} // namespace

std::unique_ptr<playback_sink> make_playback_sink() {
    return std::make_unique<wasapi_playback_sink>();
}

bool playback_supported() {
    return true;
}

#endif // _WINDOWS
