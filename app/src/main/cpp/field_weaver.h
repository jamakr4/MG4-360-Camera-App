#pragma once

#include <stddef.h>
#include <stdint.h>
#include <string.h>

/**
 * Builds the full packed frame (UYVY or YUYV) from its two fields, without combing.
 *
 * Even lines are the top field as captured. Odd lines are the bottom field where nothing moved
 * since the previous frame, and the average of the top-field lines above and below elsewhere.
 * Motion is the luma difference between two top fields, grown by one pixel; the two pixels that
 * share a chroma sample take it from the same source.
 *
 * It works before the colour conversion, on two bytes a pixel instead of four, and still areas
 * cost one copy. The camera buffer may be uncached: every line of it is read once at most.
 * Plain loops, so that the compiler vectorizes them.
 */
namespace field_weaver {
/** Luma levels over one frame, 1/25 s. Sensor noise is two or three even in poor light, so
 *  twelve is clear of it while still catching a slow pan. */
constexpr int MOTION_THRESHOLD = 12;

/** Bytes of the work buffer weave() needs. */
constexpr size_t workBytes(int width, int fieldRows) {
    return static_cast<size_t>(width + 2) * (fieldRows + 2) + static_cast<size_t>(width) * 2;
}

/**
 * @param width even; @param lumaAt byte of the first luma in a pair: 1 for UYVY, 0 for YUYV
 * @param previous luma of the last top field, width * fieldRows; read if hasPrevious, then replaced
 * @param out 2 * fieldRows lines of 2 * width bytes, no padding
 */
inline void weave(const uint8_t* top, const uint8_t* bottom, size_t stride, int width, int fieldRows,
                  int lumaAt, bool hasPrevious, uint8_t* previous, uint8_t* work, uint8_t* out) {
    const size_t line = static_cast<size_t>(width) * 2, maskLine = static_cast<size_t>(width) + 2;
    // One mask line per field line, its last byte telling whether anything in it moved.
    for (int y = 0; y < fieldRows; ++y) {
        uint8_t* __restrict current = out + 2 * y * line;
        uint8_t* __restrict before = previous + static_cast<size_t>(y) * width;
        uint8_t* __restrict moved = work + y * maskLine;
        memcpy(current, top + y * stride, line);
        const uint8_t* __restrict luma = current + lumaAt;
        uint8_t any = hasPrevious ? 0 : 255;
        if (hasPrevious) {
            for (int x = 0; x < width; ++x) {
                const uint8_t now = luma[2 * x], old = before[x];
                const uint8_t difference = now > old ? now - old : old - now;
                const uint8_t mask = difference > MOTION_THRESHOLD ? 255 : 0;
                moved[x] = mask;
                any |= mask;
                before[x] = now;
            }
        } else {
            memset(moved, 255, static_cast<size_t>(width));
            for (int x = 0; x < width; ++x) before[x] = luma[2 * x];
        }
        moved[maskLine - 1] = any;
    }

    uint8_t* __restrict column = work + fieldRows * maskLine;  // pixel x at x + 1, zero around
    uint8_t* __restrict grown = column + maskLine;
    uint8_t* __restrict bytes = grown + maskLine;
    column[0] = column[width + 1] = 0;
    for (int y = 0; y < fieldRows; ++y) {
        const uint8_t* __restrict above = out + 2 * y * line;
        const uint8_t* __restrict below = y + 1 < fieldRows ? above + 2 * line : above;
        const uint8_t* __restrict captured = bottom + y * stride;
        uint8_t* __restrict target = out + (2 * y + 1) * line;
        const uint8_t* here = work + y * maskLine;
        const uint8_t* up = y > 0 ? here - maskLine : here;
        const uint8_t* down = y + 1 < fieldRows ? here + maskLine : here;
        if (!(up[maskLine - 1] | here[maskLine - 1] | down[maskLine - 1])) {
            memcpy(target, captured, line);
            continue;
        }
        for (int x = 0; x < width; ++x) column[x + 1] = up[x] | here[x] | down[x];
        for (int x = 0; x < width; ++x) grown[x] = column[x] | column[x + 1] | column[x + 2];
        for (int pair = 0; pair < width / 2; ++pair) {
            const uint8_t first = grown[2 * pair], second = grown[2 * pair + 1];
            const uint8_t chroma = first | second;
            bytes[4 * pair] = lumaAt ? chroma : first;
            bytes[4 * pair + 1] = lumaAt ? first : chroma;
            bytes[4 * pair + 2] = lumaAt ? chroma : second;
            bytes[4 * pair + 3] = lumaAt ? second : chroma;
        }
        for (size_t i = 0; i < line; ++i) {
            const uint8_t average = static_cast<uint8_t>((above[i] + below[i] + 1) >> 1);
            target[i] = (average & bytes[i]) | (captured[i] & static_cast<uint8_t>(~bytes[i]));
        }
    }
}
}
