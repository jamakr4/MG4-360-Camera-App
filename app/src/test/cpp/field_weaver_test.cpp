#undef NDEBUG
#include "../../main/cpp/field_weaver.h"
#include <cassert>
#include <cstdlib>
#include <vector>

namespace {
constexpr int WIDTH = 34, ROWS = 11;
constexpr size_t LINE = WIDTH * 2, STRIDE = LINE + 6;
using Bytes = std::vector<uint8_t>;

uint8_t noise(unsigned& seed) { return static_cast<uint8_t>((seed = seed * 1103515245u + 12345u) >> 16); }

/** The same rules, one pixel at a time. */
Bytes expected(const Bytes& frame, const Bytes* previous, int lumaAt) {
    auto top = [&](const Bytes& f, int y, int i) { return f[y * STRIDE + i]; };
    auto moved = [&](int y, int x) {
        if (y < 0 || y >= ROWS || x < 0 || x >= WIDTH) return false;
        return !previous || std::abs(top(frame, y, 2*x+lumaAt) - top(*previous, y, 2*x+lumaAt)) > 12;
    };
    auto near = [&](int y, int x) {
        for (int dy = -1; dy <= 1; ++dy) for (int dx = -1; dx <= 1; ++dx) if (moved(y+dy, x+dx)) return true;
        return false;
    };
    Bytes out(LINE * ROWS * 2);
    for (int y = 0; y < ROWS; ++y) for (int i = 0; i < static_cast<int>(LINE); ++i) {
        out[2*y*LINE + i] = top(frame, y, i);
        const int x = i / 2;
        const bool interpolate = i % 2 == lumaAt ? near(y, x) : near(y, x & ~1) || near(y, x | 1);
        const int below = y + 1 < ROWS ? y + 1 : y;
        out[(2*y+1)*LINE + i] = interpolate ? (top(frame, y, i) + top(frame, below, i) + 1) / 2
                                            : frame[(ROWS + y) * STRIDE + i];
    }
    return out;
}
}

int main() {
    unsigned seed = 7;
    for (int lumaAt = 0; lumaAt < 2; ++lumaAt) {
        Bytes frame(STRIDE * ROWS * 2), last;
        for (auto& value : frame) value = noise(seed);
        Bytes luma(WIDTH * ROWS), out(LINE * ROWS * 2);
        // Exactly as large as promised, so that a memory checker sees any overrun.
        Bytes work(field_weaver::workBytes(WIDTH, ROWS));
        for (int step = 0; step < 60; ++step) {
            field_weaver::weave(frame.data(), frame.data() + ROWS * STRIDE, STRIDE, WIDTH, ROWS, lumaAt,
                                step > 0, luma.data(), work.data(), out.data());
            assert(out == expected(frame, step > 0 ? &last : nullptr, lumaAt));
            last = frame;
            // Nothing, a few pixels (corners included) or everything moves; the limit is 12.
            const int changes = step % 5 == 0 ? 0 : step % 5 == 4 ? 2000 : step % 5;
            for (int i = 0; i < changes; ++i) {
                const int y = noise(seed) % ROWS, x = noise(seed) % WIDTH;
                frame[y * STRIDE + 2*x + lumaAt] += 11 + noise(seed) % 4;
            }
            if (step % 7 == 0) frame[2*(WIDTH-1) + lumaAt] ^= 128;
            if (step % 7 == 1) frame[(ROWS-1) * STRIDE + lumaAt] ^= 128;
        }
    }
}
