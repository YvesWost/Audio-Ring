/*
   Audio Ring - real-time sound analysis for the scrolling string chart.

   Two independent channels (capture / playback) accept raw PCM blocks from
   the audio threads and reduce them to one point per ~33 ms: RMS loudness
   in dB plus a dominant pitch in Hz (autocorrelation on a decimated mono
   history). UI threads pull snapshots; everything is mutex-guarded and the
   whole meter is disabled by default so headless runs pay nothing.
*/

#ifndef AUDIO_RING_SOUND_METER_HPP
#define AUDIO_RING_SOUND_METER_HPP

#include <atomic>
#include <cstddef>
#include <deque>
#include <mutex>
#include <vector>

class sound_meter {
public:
    struct point {
        float db;    // RMS loudness, [-80, 0]
        float pitch; // dominant frequency in Hz, 0 = unvoiced
    };

    // PCM encoding codes follow the protobuf AudioFormat.Encoding values.
    enum encoding_code {
        enc_float = 1,
        enc_s8 = 2,
        enc_s16 = 3,
        enc_s24 = 4,
        enc_s32 = 5,
    };

    class channel {
    public:
        void feed(const void* data, size_t bytes, int encoding, int channels, int sample_rate);
        // Oldest first, at most max_points entries.
        std::vector<point> snapshot(size_t max_points) const;
        void reset();

    private:
        void analyze_hop(size_t hop, int sample_rate);
        float detect_pitch() const;

        mutable std::mutex _mutex;
        std::deque<point> _points;
        std::vector<float> _pending; // mono samples waiting for the next hop
        std::vector<float> _hist;    // decimated (~8 kHz) mono history
        int _rate = 0;
        int _decim = 1;
    };

    static sound_meter& instance();

    channel& capture() { return _capture; }
    channel& playback() { return _playback; }

    void set_enabled(bool on) { _enabled = on; }
    bool enabled() const { return _enabled; }

private:
    std::atomic_bool _enabled { false };
    channel _capture;
    channel _playback;
};

#endif // !AUDIO_RING_SOUND_METER_HPP
