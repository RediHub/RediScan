#pragma once

#include "yuv_colour.h"
#include <array>
#include <cmath>

struct FusionYuvView {
    const uint8_t* y;
    const uint8_t* u;
    const uint8_t* v;
    int width;
    int height;
    YuvRgbCoefficients colour;
};

inline float fusionLuma(const uint8_t* rgb) {
    return (77.f * rgb[0] + 150.f * rgb[1] + 29.f * rgb[2]) / 256.f;
}

// Pixel-center sampling; identity transforms reproduce source pixels exactly.
inline float fusionSamplePlane(const uint8_t* plane, int width, int height, float x, float y) {
    x = std::clamp(x, 0.f, static_cast<float>(width - 1));
    y = std::clamp(y, 0.f, static_cast<float>(height - 1));
    const int ix = static_cast<int>(x), iy = static_cast<int>(y);
    const int nx = std::min(ix + 1, width - 1), ny = std::min(iy + 1, height - 1);
    const float fx = x - ix, fy = y - iy;
    const auto top = static_cast<size_t>(iy) * width;
    const auto bottom = static_cast<size_t>(ny) * width;
    return (1 - fy) * ((1 - fx) * plane[top + ix] + fx * plane[top + nx]) +
           fy * ((1 - fx) * plane[bottom + ix] + fx * plane[bottom + nx]);
}

inline bool fusionSampleRgb(const FusionYuvView& image, double x, double y, uint8_t* rgb) {
    if (!std::isfinite(x) || !std::isfinite(y) || x < 0 || y < 0 || x > image.width - 1 || y > image.height - 1) return false;
    const int cw = (image.width + 1) / 2;
    const int x0 = static_cast<int>(x), y0 = static_cast<int>(y);
    const int x1 = std::min(x0 + 1, image.width - 1), y1 = std::min(y0 + 1, image.height - 1);
    const float fx = x - x0, fy = y - y0;
    uint8_t neighbours[4][4];
    const int xs[] = {x0,x1,x0,x1}, ys[] = {y0,y0,y1,y1};
    for (int i = 0; i < 4; ++i) {
        const size_t luma = static_cast<size_t>(ys[i])*image.width + xs[i];
        const size_t chroma = static_cast<size_t>(ys[i]/2)*cw + xs[i]/2;
        writeYuvRgb(image.y[luma],image.u[chroma],image.v[chroma],image.colour,neighbours[i]);
    }
    for (int c = 0; c < 3; ++c) rgb[c] = static_cast<uint8_t>(std::clamp(std::lround(
        (1-fy)*((1-fx)*neighbours[0][c]+fx*neighbours[1][c]) +
        fy*((1-fx)*neighbours[2][c]+fx*neighbours[3][c])),0L,255L));
    rgb[3] = 255;
    return true;
}

inline float fusionExposureWeight(float luma) {
    // Broad well-exposedness window. The nonzero floor keeps a reference in every output pixel.
    const float d = (luma - 127.5f) / 64.f;
    return 0.02f + std::exp(-0.5f * d * d);
}

inline bool fusionPixelCompatible(const uint8_t* reference, const uint8_t* candidate,
                                  float photometricGain, bool hdr) {
    if (!std::isfinite(photometricGain) || photometricGain < 0.25f || photometricGain > 4.f) return false;
    const float base = fusionLuma(reference), value = fusionLuma(candidate);
    // Clipped reference pixels can gain information from a registered, well-exposed HDR frame.
    // The caller's alignment/motion mask still applies; clipped pixels alone never authorize a frame.
    if (hdr && (base >= 247.f || base <= 8.f)) {
        if (value <= 8.f || value >= 247.f) return false;
        // A newly appeared dark object is not highlight recovery. The candidate must
        // predict the same clipped pixel after accounting for exposure difference.
        for (int channel = 0; channel < 3; ++channel) {
            const float predicted = std::clamp(candidate[channel] * photometricGain, 0.f, 255.f);
            if (std::abs(predicted - reference[channel]) > 18.f) return false;
        }
        return true;
    }
    if (std::abs(value * photometricGain - base) > 18.f) return false;
    // Reject chromatic changes as well as luminance changes (e.g. a moving coloured object).
    for (int channel = 0; channel < 3; ++channel) {
        if (std::abs(candidate[channel] * photometricGain - reference[channel]) > 26.f) return false;
    }
    return true;
}

// Fade toward the reference before the rejection boundary, rather than creating
// a visible on/off brightness contour at the per-pixel motion threshold.
inline float fusionPixelConfidence(const uint8_t* reference, const uint8_t* candidate,
                                   float gain, bool hdr) {
    if (!fusionPixelCompatible(reference, candidate, gain, hdr)) return 0.f;
    const float base = fusionLuma(reference);
    const bool clipped = hdr && (base >= 247.f || base <= 8.f);
    float error = 0.f;
    for (int c = 0; c < 3; ++c) {
        const float predicted = clipped ? std::clamp(candidate[c] * gain, 0.f, 255.f) : candidate[c] * gain;
        error = std::max(error, std::abs(predicted - reference[c]));
    }
    const float t = std::clamp((error - 6.f) / 12.f, 0.f, 1.f);
    return 1.f - t * t * (3.f - 2.f * t);
}

// One display-referred curve for every exposure and every output region. Preserve
// midtones, reserving a small highlight shoulder for recovered values above 255.
inline float fusionHdrToneMap(float value) {
    if (value <= 240.f) return std::max(0.f, value);
    const float excess = value - 240.f;
    return 240.f + 15.f * excess / (15.f + excess);
}
