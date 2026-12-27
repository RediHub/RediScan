#pragma once

#include <cstdint>

#include <opencv2/core.hpp>

// Zero-copy wrap of a Y-plane (grayscale) buffer into a cv::Mat. `ptr` must
// stay valid for the returned Mat's lifetime (it aliases the caller's
// buffer, no copy). Respects rowStride != width explicitly — hardware pads
// rows, and feeding width as the Mat step produces a sheared image
// (SPEC.md §5: "the single most common bug in this file"). Both the
// production detect path and the stride-proving test call this exact
// function, so there is only one place this can go wrong.
cv::Mat wrapYPlane(uint8_t* ptr, int width, int height, int rowStride);
