#pragma once

#include <array>
#include <cstdint>

namespace ambient_light {
using LumaGrid = std::array<uint8_t, 12 * 9>;

inline void sampleField(const uint8_t* field, int width, int height, int stride, int yOffset, LumaGrid& luma) {
    // The reference montage shows road between the outer skyline and inner sill.
    // Opposite 90-degree rotations put this band at the SAME raw field rows on both sides.
    // Three longitudinal patches span front, centre and rear, clear of the fisheye ends.
    int i = 0;
    for (int r = 0; r < 9; ++r) {
        const auto* row = field + ((24 + 4 * r) * height / 100) * stride;
        for (int c = 0; c < 12; ++c) {
            const int x = (19 + 23 * (c / 4) + 4 * (c % 4)) * width / 100;
            luma[i++] = row[2 * x + yOffset];
        }
    }
}
} // namespace ambient_light
