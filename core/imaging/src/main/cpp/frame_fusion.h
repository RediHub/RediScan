#pragma once
#include "frame_fusion_pixels.h"
#include <vector>

struct FrameFusionReport {
    int usedFrames = 1;
    int referenceIndex = 0;
    int rejectedFrames = 0;
    bool hdrUsed = false;
};

// Writes the chosen reference on alignment failure; never resamples the reference itself.
FrameFusionReport fuseYuvFrames(const std::vector<FusionYuvView>& frames, bool hdr, int rotation,
                                uint8_t* output, size_t outputStride);
