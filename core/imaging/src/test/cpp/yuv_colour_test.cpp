// Standalone, camera-free host test for the exact production conversion loop.
// c++ -std=c++17 -fsanitize=address,undefined -fno-omit-frame-pointer \
//   core/imaging/src/test/cpp/yuv_colour_test.cpp -o /tmp/rediscan_yuv_colour_test
// ASAN_OPTIONS=detect_leaks=0 /tmp/rediscan_yuv_colour_test
// Leak detector is disabled only when the execution sandbox runs under ptrace.
#include "../../main/cpp/yuv_colour.h"
#include <cassert>
#include <cmath>
#include <cstdio>
#include <vector>

struct Plane {
    int width, height, row, pixel, prefix;
    std::vector<uint8_t> bytes;
    Plane(int w, int h, int p, int padding, int offset, int seed)
        : width(w), height(h), row(w * p + padding), pixel(p), prefix(offset),
          bytes(offset + (h - 1) * row + (w - 1) * p + 1 + 4, 0xEE) {
        for (int y = 0; y < h; ++y) for (int x = 0; x < w; ++x)
            bytes[prefix + y * row + x * pixel] = (seed + 13 * x + 37 * y) % 256;
    }
    const uint8_t* base() const { return bytes.data() + prefix; }
    uint8_t sample(int x, int y) const { return base()[y * row + x * pixel]; }
};

int main() {
    int colourChecks = 0;
    for (int matrix : {601, 709}) for (bool full : {false, true}) {
        const double kr = matrix == 601 ? .299 : .2126;
        const double kb = matrix == 601 ? .114 : .0722;
        for (int y = 0; y <= 255; ++y) for (int u : {0, 16, 64, 90, 128, 180, 240, 255})
            for (int v : {0, 16, 64, 90, 128, 180, 240, 255}) {
                const double lum = full ? y : (y - 16) * (255. / 219);
                const double cb = (u - 128) * (full ? 1 : 255. / 224);
                const double cr = (v - 128) * (full ? 1 : 255. / 224);
                const double expected[3] = {
                    lum + 2 * (1 - kr) * cr,
                    lum - 2 * kb * (1 - kb) / (1 - kr - kb) * cb - 2 * kr * (1 - kr) / (1 - kr - kb) * cr,
                    lum + 2 * (1 - kb) * cb,
                };
                uint8_t rgb[4];
                writeYuvRgb(y, u, v, yuvRgbCoefficients(matrix, full), rgb);
                for (int c = 0; c < 3; ++c) {
                    const int reference = static_cast<int>(std::clamp(std::round(expected[c]), 0., 255.));
                    assert(std::abs(reference - rgb[c]) <= 1);
                    ++colourChecks;
                }
                assert(rgb[3] == 255);
            }
    }
    int frameChecks = 0;
    for (int w = 1; w <= 9; ++w) for (int h = 1; h <= 7; ++h)
        for (int pixel = 1; pixel <= 3; ++pixel) for (int padding = 0; padding <= 3; ++padding)
            for (int rotation : {0, 90, 180, 270}) {
                const Plane y(w, h, pixel, padding, 3, 10);
                const Plane u((w + 1) / 2, (h + 1) / 2, 2, padding + 1, 1, 80);
                const Plane v((w + 1) / 2, (h + 1) / 2, 3, padding + 2, 2, 140);
                const bool swapped = rotation == 90 || rotation == 270;
                const int dw = swapped ? h : w;
                const int dh = swapped ? w : h;
                const int stride = dw * 4 + 7;
                std::vector<uint8_t> out(3 + dh * stride + 5, 0xAD);
                const auto coefficients = yuvRgbCoefficients(709, false);
                convertYuv420ToRgba(y.base(), u.base(), v.base(), w, h, y.row, y.pixel,
                                   u.row, u.pixel, v.row, v.pixel, rotation, coefficients,
                                   out.data() + 3, stride);
                for (int dy = 0; dy < dh; ++dy) for (int dx = 0; dx < dw; ++dx) {
                    int sx = dx, sy = dy;
                    if (rotation == 90) { sx = dy; sy = h - 1 - dx; }
                    else if (rotation == 180) { sx = w - 1 - dx; sy = h - 1 - dy; }
                    else if (rotation == 270) { sx = w - 1 - dy; sy = dx; }
                    uint8_t expected[4];
                    writeYuvRgb(y.sample(sx, sy), u.sample(sx / 2, sy / 2),
                                v.sample(sx / 2, sy / 2), coefficients, expected);
                    for (int c = 0; c < 4; ++c) assert(out[3 + dy * stride + dx * 4 + c] == expected[c]);
                }
                for (int i = 0; i < 3; ++i) assert(out[i] == 0xAD);
                for (int i = 3 + dh * stride; i < static_cast<int>(out.size()); ++i) assert(out[i] == 0xAD);
                for (int dy = 0; dy < dh; ++dy) for (int i = dw * 4; i < stride; ++i)
                    assert(out[3 + dy * stride + i] == 0xAD);
                ++frameChecks;
            }
    std::printf("%d colour comparisons and %d padded/sliced/rotated frame conversions passed\n", colourChecks, frameChecks);

    int planeCopyChecks = 0;
    for (int w : {1, 2, 7, 15, 16, 17, 31, 32, 33, 65}) {
        for (int h : {1, 2, 5}) {
            for (int pixel : {1, 2, 3}) {
                for (int padding : {0, 1, 7}) {
                    const Plane src(w, h, pixel, padding, 3, 21);
                    std::vector<uint8_t> dst(static_cast<size_t>(w) * h + 8, 0x5A);
                    copyYuvPlane(src.base(), w, h, src.row, src.pixel, dst.data() + 4);
                    for (int y = 0; y < h; ++y) {
                        for (int x = 0; x < w; ++x) {
                            assert(dst[4 + y * w + x] == src.sample(x, y));
                        }
                    }
                    for (int i = 0; i < 4; ++i) assert(dst[i] == 0x5A);
                    for (int i = 4 + w * h; i < static_cast<int>(dst.size()); ++i) assert(dst[i] == 0x5A);
                    ++planeCopyChecks;
                }
            }
        }
    }
    std::printf("%d copyYuvPlane checks passed\n", planeCopyChecks);
}
