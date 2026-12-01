#pragma once

#include "ambient_luma_grid.h"
#include <cstdint>
#include <mutex>

// A passive luma mailbox owned by one CameraSession.
// The capture loop never waits on the worker and never hands out an mmap pointer.
class AmbientMirrorTap {
public:
    static constexpr int samples = std::tuple_size<ambient_light::LumaGrid>::value;
    struct Reading {
        int64_t timeMs = 0;
        ambient_light::LumaGrid y{};
    };

    void setStreaming(bool streaming) {
        std::lock_guard<std::mutex> lock(dataMutex_);
        streaming_ = streaming;
        latest_ = {};
    }

    void publish(const uint8_t* field, int width, int height, int stride, int yOffset,
                 int64_t nowMs, int generation) {
        if (height <= 0 || nowMs < nextMs_) return;
        std::unique_lock<std::mutex> lock(dataMutex_, std::try_to_lock);
        if (!lock || !streaming_) return;
        ambient_light::sampleField(field, width, height, stride, yOffset, latest_.y);
        generation_ = generation;
        latest_.timeMs = nowMs;
        // Keep phase at 3 Hz even on a 25 fps camera.
        nextMs_ = nowMs - nextMs_ < 100 ? nextMs_ + 333 : nowMs + 333;
    }

    bool read(int generation, int64_t afterMs, Reading& out) {
        std::lock_guard<std::mutex> lock(dataMutex_);
        if (!streaming_ || generation != generation_ || latest_.timeMs <= afterMs) return false;
        out = latest_;
        return true;
    }

private:
    std::mutex dataMutex_;
    bool streaming_ = false;
    int generation_ = 0;
    int64_t nextMs_ = 0;
    Reading latest_;
};
