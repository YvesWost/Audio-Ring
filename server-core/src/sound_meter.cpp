#include "sound_meter.hpp"

#include <algorithm>
#include <cmath>
#include <cstring>

namespace {
    constexpr size_t max_points = 300;   // 10 s at 30 fps
    constexpr int hist_size = 512;       // ~64 ms at 8 kHz
    constexpr float silence_db = -80.0f;

    inline float read_sample(const uint8_t* p, int encoding) {
        switch (encoding) {
        case sound_meter::enc_float: {
            float v;
            std::memcpy(&v, p, 4);
            return v;
        }
        case sound_meter::enc_s8:
            return (float)((int)p[0] - 128) / 128.0f;
        case sound_meter::enc_s16: {
            int16_t v;
            std::memcpy(&v, p, 2);
            return (float)v / 32768.0f;
        }
        case sound_meter::enc_s24: {
            int32_t v = (int32_t)((uint32_t)p[0] | ((uint32_t)p[1] << 8) | ((uint32_t)p[2] << 16));
            if (v & 0x800000) {
                v |= (int32_t)0xFF000000;
            }
            return (float)v / 8388608.0f;
        }
        case sound_meter::enc_s32: {
            int32_t v;
            std::memcpy(&v, p, 4);
            return (float)((double)v / 2147483648.0);
        }
        default:
            return 0.0f;
        }
    }

    inline int sample_size(int encoding) {
        switch (encoding) {
        case sound_meter::enc_float:
        case sound_meter::enc_s32:
            return 4;
        case sound_meter::enc_s16:
            return 2;
        case sound_meter::enc_s24:
            return 3;
        case sound_meter::enc_s8:
            return 1;
        default:
            return 0;
        }
    }
}

sound_meter& sound_meter::instance() {
    static sound_meter meter;
    return meter;
}

void sound_meter::channel::feed(const void* data, size_t bytes, int encoding, int channels, int sample_rate) {
    const int ss = sample_size(encoding);
    if (ss == 0 || channels <= 0 || sample_rate <= 0 || data == nullptr) {
        return;
    }
    const size_t frame_bytes = (size_t)ss * channels;
    const size_t frames = bytes / frame_bytes;
    if (frames == 0) {
        return;
    }

    std::lock_guard lk(_mutex);
    if (sample_rate != _rate) {
        _rate = sample_rate;
        _decim = std::max(1, sample_rate / 8000);
        _pending.clear();
        _hist.clear();
    }

    const uint8_t* p = (const uint8_t*)data;
    const size_t hop = (size_t)std::max(1, sample_rate / 30);

    // Mix to mono and accumulate; also feed the decimated pitch history in
    // groups of _decim samples (a box average doubles as a cheap low-pass).
    float group_sum = 0.0f;
    int group_n = 0;
    for (size_t i = 0; i < frames; ++i) {
        float mono = 0.0f;
        for (int c = 0; c < channels; ++c) {
            mono += read_sample(p + i * frame_bytes + (size_t)c * ss, encoding);
        }
        mono /= (float)channels;
        _pending.push_back(mono);
        group_sum += mono;
        if (++group_n == _decim) {
            _hist.push_back(group_sum / (float)_decim);
            group_sum = 0.0f;
            group_n = 0;
        }
    }
    if (_hist.size() > hist_size) {
        _hist.erase(_hist.begin(), _hist.begin() + (_hist.size() - hist_size));
    }

    while (_pending.size() >= hop) {
        analyze_hop(hop, sample_rate);
        _pending.erase(_pending.begin(), _pending.begin() + hop);
    }
    // A stalled stream must not grow the pending buffer without bound.
    if (_pending.size() > hop * 4) {
        _pending.erase(_pending.begin(), _pending.end() - hop);
    }
}

void sound_meter::channel::analyze_hop(size_t hop, int sample_rate) {
    double sum = 0.0;
    for (size_t i = 0; i < hop; ++i) {
        sum += (double)_pending[i] * _pending[i];
    }
    const float rms = (float)std::sqrt(sum / (double)hop);
    float db = 20.0f * std::log10(rms + 1e-9f);
    db = std::clamp(db, silence_db, 0.0f);

    float pitch = 0.0f;
    if (db > -55.0f) {
        pitch = detect_pitch();
    }

    _points.push_back({ db, pitch });
    if (_points.size() > max_points) {
        _points.pop_front();
    }
}

float sound_meter::channel::detect_pitch() const {
    const size_t n = _hist.size();
    if (n < hist_size / 2 || _rate <= 0) {
        return 0.0f;
    }
    const float drate = (float)_rate / (float)_decim;
    const int min_lag = std::max(2, (int)(drate / 1200.0f)); // up to 1200 Hz
    const int max_lag = std::min((int)n / 2, (int)(drate / 60.0f)); // down to 60 Hz
    if (max_lag <= min_lag) {
        return 0.0f;
    }

    const float* x = _hist.data();
    double e0 = 0.0;
    for (size_t i = 0; i < n; ++i) {
        e0 += (double)x[i] * x[i];
    }
    if (e0 <= 1e-9) {
        return 0.0f;
    }

    float best_score = 0.0f;
    int best_lag = 0;
    for (int lag = min_lag; lag <= max_lag; ++lag) {
        double corr = 0.0, el = 0.0;
        const size_t count = n - lag;
        for (size_t i = 0; i < count; ++i) {
            corr += (double)x[i] * x[i + lag];
            el += (double)x[i + lag] * x[i + lag];
        }
        const float score = (float)(corr / std::sqrt(e0 * el + 1e-12));
        if (score > best_score) {
            best_score = score;
            best_lag = lag;
        }
    }
    if (best_score < 0.35f || best_lag == 0) {
        return 0.0f;
    }
    return drate / (float)best_lag;
}

std::vector<sound_meter::point> sound_meter::channel::snapshot(size_t max) const {
    std::lock_guard lk(_mutex);
    std::vector<point> out;
    const size_t count = std::min(max, _points.size());
    out.reserve(count);
    auto it = _points.end() - (std::ptrdiff_t)count;
    for (; it != _points.end(); ++it) {
        out.push_back(*it);
    }
    return out;
}

void sound_meter::channel::reset() {
    std::lock_guard lk(_mutex);
    _points.clear();
    _pending.clear();
    _hist.clear();
}
