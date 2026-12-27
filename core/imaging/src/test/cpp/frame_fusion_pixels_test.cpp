// Standalone host tests for the exact production fusion sampler and pixel gate.
// c++ -std=c++17 -Wall -Wextra -Werror -fsanitize=address,undefined -fno-omit-frame-pointer core/imaging/src/test/cpp/frame_fusion_pixels_test.cpp -o /tmp/rediscan_frame_fusion_pixels_test
// ASAN_OPTIONS=detect_leaks=0 /tmp/rediscan_frame_fusion_pixels_test
#include "../../main/cpp/frame_fusion_pixels.h"

#include <array>
#include <cassert>
#include <cmath>
#include <cstdio>
#include <limits>

namespace {

const auto kNeutral709 = yuvRgbCoefficients(709, true);

void assertRgbEquals(const uint8_t* actual, const uint8_t* expected) {
    for (int channel = 0; channel < 4; ++channel) assert(actual[channel] == expected[channel]);
}

void identitySamplingPreservesEveryOddSizedPixelAndItsChroma() {
    // 3x3 luma uses a 2x2 chroma grid. Distinct chroma values make odd right/bottom
    // border addressing observable instead of testing only neutral grayscale.
    const std::array<uint8_t, 9> y = {16, 63, 111, 149, 187, 222, 35, 95, 240};
    const std::array<uint8_t, 4> u = {90, 132, 178, 220};
    const std::array<uint8_t, 4> v = {210, 164, 116, 72};
    const FusionYuvView image{y.data(), u.data(), v.data(), 3, 3, kNeutral709};

    for (int py = 0; py < image.height; ++py) {
        for (int px = 0; px < image.width; ++px) {
            uint8_t expected[4];
            uint8_t actual[4] = {};
            writeYuvRgb(y[py * image.width + px], u[(py / 2) * 2 + px / 2],
                        v[(py / 2) * 2 + px / 2], image.colour, expected);
            assert(fusionSampleRgb(image, px, py, actual));
            assertRgbEquals(actual, expected);
        }
    }

    // Integer sampling of a strided plane must be exact at the final odd edge too.
    assert(fusionSamplePlane(y.data(), 3, 3, 2.f, 2.f) == 240.f);
    assert(fusionSamplePlane(u.data(), 2, 2, 1.f, 1.f) == 220.f);
}

void fractionalCoordinatesUseBilinearPixelCenterSampling() {
    const std::array<uint8_t, 4> luma = {20, 60, 100, 140};
    const uint8_t neutral[] = {128};
    const FusionYuvView image{luma.data(), neutral, neutral, 2, 2, kNeutral709};

    // The four luma neighbors average to 80; neutral chroma preserves that RGB value.
    uint8_t rgb[4] = {};
    assert(fusionSampleRgb(image, 0.5, 0.5, rgb));
    const uint8_t expected[] = {80, 80, 80, 255};
    assertRgbEquals(rgb, expected);

    const std::array<uint8_t, 4> plane = {0, 100, 200, 240};
    assert(fusionSamplePlane(plane.data(), 2, 2, 0.5f, 0.5f) == 135.f);
    assert(fusionSamplePlane(plane.data(), 2, 2, 1.f, 0.5f) == 170.f);
}

void rgbSamplerRejectsOutOfBoundsAndNonFiniteCoordinatesWithoutWriting() {
    const uint8_t y[] = {80, 90, 100, 110};
    const uint8_t neutral[] = {128};
    const FusionYuvView image{y, neutral, neutral, 2, 2, kNeutral709};
    const double nan = std::numeric_limits<double>::quiet_NaN();
    const double infinity = std::numeric_limits<double>::infinity();
    const std::array<std::array<double, 2>, 8> invalid = {{{-0.001, 0}, {0, -0.001},
        {1.001, 0}, {0, 1.001}, {nan, 0}, {0, nan}, {infinity, 1}, {1, -infinity}}};

    for (const auto& coordinate : invalid) {
        uint8_t output[] = {11, 22, 33, 44};
        assert(!fusionSampleRgb(image, coordinate[0], coordinate[1], output));
        const uint8_t untouched[] = {11, 22, 33, 44};
        assertRgbEquals(output, untouched);
    }
}

void movingBlackTextOnWhiteIsRejectedBeforeItCanCreateGrayGhosts() {
    const uint8_t whiteReference[] = {255, 255, 255};
    const uint8_t blackMovingText[] = {0, 0, 0};
    const int naiveAverage = (whiteReference[0] + blackMovingText[0]) / 2;

    assert(naiveAverage == 127);
    assert(!fusionPixelCompatible(whiteReference, blackMovingText, 1.f, false));
}

void similarLumaDoesNotAllowAChromaticChange() {
    const uint8_t grayReference[] = {80, 80, 80};
    const uint8_t redCandidate[] = {255, 0, 26};

    // Their weighted luma differs by less than the gate, so this exercises the channel test.
    assert(std::abs(fusionLuma(grayReference) - fusionLuma(redCandidate)) < 18.f);
    assert(!fusionPixelCompatible(grayReference, redCandidate, 1.f, false));
}

void hdrGateAcceptsPhotometricExposureChangesAndRecoversClippedReferencePixels() {
    const uint8_t reference[] = {100, 100, 100};
    const uint8_t darkerCandidate[] = {80, 80, 80};
    assert(!fusionPixelCompatible(reference, darkerCandidate, 1.f, false));
    assert(fusionPixelCompatible(reference, darkerCandidate, 1.25f, true));

    const uint8_t clippedWhiteReference[] = {255, 255, 255};
    const uint8_t recoveredHighlight[] = {210, 190, 170};
    const uint8_t stillClipped[] = {255, 255, 255};
    const uint8_t movingDarkObject[] = {50, 50, 50};
    assert(fusionPixelCompatible(clippedWhiteReference, recoveredHighlight, 1.5f, true));
    assert(!fusionPixelCompatible(clippedWhiteReference, stillClipped, 1.f, true));
    assert(!fusionPixelCompatible(clippedWhiteReference, movingDarkObject, 2.f, true));

    const uint8_t clippedBlackReference[] = {0, 0, 0};
    const uint8_t recoveredShadow[] = {25, 30, 35};
    assert(fusionPixelCompatible(clippedBlackReference, recoveredShadow, 0.5f, true));
}

void hdrToneMapPreservesMidtonesAndCompressesHighlightsMonotonically() {
    assert(fusionHdrToneMap(0.f) == 0.f);
    assert(fusionHdrToneMap(128.f) == 128.f);
    assert(fusionHdrToneMap(240.f) == 240.f);
    assert(std::abs(fusionHdrToneMap(255.f) - 247.5f) < 0.001f);
    assert(std::abs(fusionHdrToneMap(480.f) - 254.11765f) < 0.001f);
    float previous = fusionHdrToneMap(240.f);
    for (int value = 241; value <= 4096; ++value) {
        const float mapped = fusionHdrToneMap(static_cast<float>(value));
        assert(mapped >= previous);
        assert(mapped <= 255.f);
        previous = mapped;
    }
}

void hdrConfidenceTracksNormalizedExposureErrorWithASmoothFade() {
    const uint8_t reference[] = {180, 180, 180};
    float previous = 1.f;
    for (int value = 180; value <= 198; ++value) {
        const uint8_t candidate[] = {
            static_cast<uint8_t>(value), static_cast<uint8_t>(value), static_cast<uint8_t>(value),
        };
        const float confidence = fusionPixelConfidence(reference, candidate, 1.f, true);
        assert(confidence >= 0.f && confidence <= 1.f);
        assert(confidence <= previous);
        assert(previous - confidence <= 0.126f);
        previous = confidence;
    }
    assert(previous == 0.f);

    const uint8_t darker[] = {64, 64, 64};
    const uint8_t brighter[] = {255, 255, 255};
    const uint8_t clippedWhite[] = {255, 255, 255};
    const uint8_t recoveredHighlight[] = {120, 120, 120};
    const uint8_t movingDarkObject[] = {50, 50, 50};
    const uint8_t clippedShadow[] = {5, 5, 5};
    const uint8_t recoveredShadow[] = {10, 10, 10};
    const uint8_t movingBrightObject[] = {80, 80, 80};

    const uint8_t midtone[] = {128, 128, 128};
    assert(fusionPixelConfidence(midtone, darker, 2.f, true) == 1.f);
    assert(fusionPixelConfidence(midtone, brighter, 0.5f, true) == 1.f);
    assert(fusionPixelConfidence(clippedWhite, recoveredHighlight, 2.f, true) > 0.f);
    assert(fusionPixelConfidence(clippedWhite, movingDarkObject, 2.f, true) == 0.f);
    assert(fusionPixelConfidence(clippedShadow, recoveredShadow, 0.5f, true) == 1.f);
    assert(fusionPixelConfidence(clippedShadow, movingBrightObject, 0.5f, true) == 0.f);
}

void invalidPhotometricGainsAreRejectedAndDocumentedLimitsAreInclusive() {
    const uint8_t reference[] = {60, 60, 60};
    const uint8_t quarterCandidate[] = {240, 240, 240};
    const uint8_t fourfoldCandidate[] = {15, 15, 15};
    assert(fusionPixelCompatible(reference, quarterCandidate, 0.25f, false));
    assert(fusionPixelCompatible(reference, fourfoldCandidate, 4.f, false));

    const double nan = std::numeric_limits<double>::quiet_NaN();
    const float infinity = std::numeric_limits<float>::infinity();
    const std::array<float, 7> invalidGains = {
        0.f, -1.f, 0.249f, 4.001f, infinity, -infinity, static_cast<float>(nan),
    };
    for (float gain : invalidGains) {
        assert(!fusionPixelCompatible(reference, reference, gain, false));
    }
}

}  // namespace

int main() {
    identitySamplingPreservesEveryOddSizedPixelAndItsChroma();
    fractionalCoordinatesUseBilinearPixelCenterSampling();
    rgbSamplerRejectsOutOfBoundsAndNonFiniteCoordinatesWithoutWriting();
    movingBlackTextOnWhiteIsRejectedBeforeItCanCreateGrayGhosts();
    similarLumaDoesNotAllowAChromaticChange();
    hdrGateAcceptsPhotometricExposureChangesAndRecoversClippedReferencePixels();
    hdrToneMapPreservesMidtonesAndCompressesHighlightsMonotonically();
    hdrConfidenceTracksNormalizedExposureErrorWithASmoothFade();
    invalidPhotometricGainsAreRejectedAndDocumentedLimitsAreInclusive();
    std::puts("frame fusion pixel sampler and compatibility tests passed");
}
