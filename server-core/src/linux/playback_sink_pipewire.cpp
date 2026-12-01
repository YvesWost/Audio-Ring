/*
   Audio Share - playback sink stub for platforms without an implementation yet.
*/
#include "playback_sink.hpp"

#include <stdexcept>

namespace {

class unsupported_playback_sink final : public playback_sink {
public:
    void start(const std::string&, int, int) override {
        throw std::runtime_error("playback from the phone is only implemented on Windows for now");
    }
    void stop() override {}
    void push(const void*, size_t) override {}
    bool is_running() const override { return false; }
};

} // namespace

std::unique_ptr<playback_sink> make_playback_sink() {
    return std::make_unique<unsupported_playback_sink>();
}

bool playback_supported() {
    return false;
}
