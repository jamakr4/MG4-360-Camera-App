#include "../../main/cpp/ambient_mirror_tap.h"
#include <cassert>
#include <vector>

int main() {
    constexpr int width = 720, height = 240, stride = 1472;
    for (int fps : {25, 30}) {
        for (int yOffset : {0, 1}) {
            AmbientMirrorTap tap;
            tap.setStreaming(true);
            std::vector<uint8_t> packed(stride * 2 * height, 255);
            for (int y = 0; y < height; ++y)
                for (int x = 0; x < width; ++x)
                    packed[y * stride + 2 * x + yOffset] = 77;
            AmbientMirrorTap::Reading out;
            int count = 0;
            int64_t last = 0;
            for (int frame = 0; frame < 10 * fps; ++frame) {
                tap.publish(packed.data(), width, height, stride, yOffset, 1000 + frame * 1000 / fps, 1);
                if (!tap.read(1, last, out)) continue;
                for (auto y : out.y) assert(y == 77);
                last = out.timeMs;
                ++count;
            }
            assert(count == 30);
            assert(!tap.read(3, 0, out)); // Old sample after re-enable.
            tap.setStreaming(false);
            assert(!tap.read(1, 0, out));
        }
    }
}
