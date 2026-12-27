#include "frame_fusion.h"
#include "gpu_warp.h"
#include <opencv2/core.hpp>
#include <opencv2/imgproc.hpp>
#include <opencv2/features2d.hpp>
#include <opencv2/calib3d.hpp>
#include <algorithm>
#include <cmath>
#include <atomic>
#include <optional>

namespace {
struct AlignedFrame {
    int index;
    cv::Mat inverse;
    cv::Mat motionMask;
    float gain;
};

float sampleConfidence(const cv::Mat& mask, float x, float y) {
    x = std::clamp(x, 0.f, static_cast<float>(mask.cols - 1));
    y = std::clamp(y, 0.f, static_cast<float>(mask.rows - 1));
    const int x0 = static_cast<int>(x), y0 = static_cast<int>(y);
    const int x1 = std::min(x0 + 1, mask.cols - 1), y1 = std::min(y0 + 1, mask.rows - 1);
    const float fx = x - x0, fy = y - y0;
    return (1-fy)*((1-fx)*mask.at<float>(y0,x0)+fx*mask.at<float>(y0,x1)) +
        fy*((1-fx)*mask.at<float>(y1,x0)+fx*mask.at<float>(y1,x1));
}

float exposureWeight(float luma) {
    // Evaluate exponentials once, not once per exposure for every 50MP pixel.
    static const auto weights = [] {
        std::array<float,256> values{};
        for (int i = 0; i < 256; ++i) values[i] = fusionExposureWeight(static_cast<float>(i));
        return values;
    }();
    luma = std::clamp(luma, 0.f, 255.f);
    const int lo = static_cast<int>(luma), hi = std::min(lo + 1, 255);
    return weights[lo] + (weights[hi] - weights[lo]) * (luma - lo);
}

float referenceHdrWeight(float luma) {
    // Clipped reference pixels contain no recoverable detail. Fade their reliability
    // smoothly, giving measured bracket information priority without a clipping step.
    const float shadow = std::clamp(luma / 16.f, 0.f, 1.f);
    const float highlight = std::clamp((255.f - luma) / 24.f, 0.f, 1.f);
    const float quality = std::min(shadow * shadow * (3.f - 2.f * shadow),
        highlight * highlight * (3.f - 2.f * highlight));
    return std::max(0.001f, exposureWeight(luma) * quality);
}

cv::Mat smallLuma(const FusionYuvView& frame, cv::Size size) {
    cv::Mat packed(frame.height, frame.width, CV_8U, const_cast<uint8_t*>(frame.y));
    cv::Mat small;
    cv::resize(packed, small, size, 0, 0, cv::INTER_AREA);
    small.convertTo(small, CV_8U, frame.colour.yScale / 256., -frame.colour.yOffset * frame.colour.yScale / 256.);
    return small;
}

double sharpness(const cv::Mat& gray) {
    cv::Mat smooth, laplacian;
    cv::GaussianBlur(gray, smooth, cv::Size(3, 3), 0.8);
    cv::Laplacian(smooth, laplacian, CV_32F);
    cv::Scalar mean, deviation;
    cv::meanStdDev(laplacian, mean, deviation);
    return deviation[0] * deviation[0];
}

bool registerFrame(const cv::Mat& reference, const cv::Mat& candidate, cv::Mat& transform) {
    auto orb = cv::ORB::create(1200);
    std::vector<cv::KeyPoint> a, b;
    cv::Mat da, db;
    orb->detectAndCompute(reference, cv::noArray(), a, da);
    orb->detectAndCompute(candidate, cv::noArray(), b, db);
    if (da.rows < 24 || db.rows < 24) return false;
    std::vector<std::vector<cv::DMatch>> matches;
    cv::BFMatcher(cv::NORM_HAMMING).knnMatch(db, da, matches, 2);
    std::vector<cv::Point2f> from, to;
    for (const auto& pair : matches) {
        if (pair.size() == 2 && pair[0].distance < 0.7f * pair[1].distance) {
            from.push_back(b[pair[0].queryIdx].pt);
            to.push_back(a[pair[0].trainIdx].pt);
        }
    }
    if (from.size() < 24) return false;
    cv::Mat inliers;
    transform = cv::findHomography(from, to, cv::RANSAC, 1.5, inliers, 1000, 0.995);
    if (transform.empty() || cv::countNonZero(inliers) < 24 || cv::countNonZero(inliers) < from.size() * 0.65) return false;
    std::vector<cv::Point2f> coverage;
    for (int i = 0; i < inliers.rows; ++i) if (inliers.at<uint8_t>(i)) coverage.push_back(to[i]);
    const auto box = cv::boundingRect(coverage);
    if (box.area() < reference.total() * 0.15) return false;
    const float w = reference.cols - 1.f, h = reference.rows - 1.f;
    std::vector<cv::Point2f> corners{{0,0},{w,0},{w,h},{0,h}}, projected;
    cv::perspectiveTransform(corners, projected, transform);
    const double maximumShift = std::hypot(w, h) * 0.08;
    for (int i = 0; i < 4; ++i) {
        if (!std::isfinite(projected[i].x) || !std::isfinite(projected[i].y) || cv::norm(projected[i] - corners[i]) > maximumShift) return false;
        const double edge = cv::norm(projected[i] - projected[(i + 1) % 4]);
        const double original = cv::norm(corners[i] - corners[(i + 1) % 4]);
        if (edge < original * 0.92 || edge > original * 1.08) return false;
    }
    return true;
}

float photometricGain(const cv::Mat& reference, const cv::Mat& warped, const cv::Mat& valid) {
    std::vector<float> ratios;
    ratios.reserve(reference.total() / 16);
    for (int y = 0; y < reference.rows; y += 4) for (int x = 0; x < reference.cols; x += 4) {
        const int a = reference.at<uint8_t>(y,x), b = warped.at<uint8_t>(y,x);
        if (valid.at<uint8_t>(y,x) && a > 24 && a < 230 && b > 24 && b < 230) ratios.push_back(a / static_cast<float>(b));
    }
    if (ratios.size() < 64) return NAN;
    auto middle = ratios.begin() + ratios.size() / 2;
    std::nth_element(ratios.begin(), middle, ratios.end());
    return *middle;
}
void convertYuv420ToRgbaParallel(const FusionYuvView& f, cv::Mat& dst) {
    const int w = f.width, h = f.height;
    const int uvStride = (w + 1) / 2;
    const int bands = (h + 31) / 32;
    cv::parallel_for_(cv::Range(0, bands), [&](const cv::Range& r) {
        for (int b = r.start; b < r.end; ++b) {
            const int yStart = b * 32;
            const int yEnd = std::min(h, yStart + 32);
            convertYuv420ToRgbaRows(f.y, f.u, f.v, w, h, w, 1,
                uvStride, 1, uvStride, 1, 0, f.colour, dst.data, dst.step, yStart, yEnd);
        }
    });
}
}

FrameFusionReport fuseYuvFrames(const std::vector<FusionYuvView>& frames, bool hdr, int rotation,
                                uint8_t* output, size_t outputStride) {
    FrameFusionReport report;
    const int width = frames[0].width, height = frames[0].height;
    const double scale = std::min(1., 640. / std::max(width, height));
    const cv::Size smallSize(std::max(1, static_cast<int>(std::lround(width * scale))),
                             std::max(1, static_cast<int>(std::lround(height * scale))));
    std::vector<cv::Mat> small(frames.size());
    if (frames.size() > 1) {
        cv::parallel_for_(cv::Range(0, static_cast<int>(frames.size())), [&](const cv::Range& range) {
            for (int i = range.start; i < range.end; ++i) {
                small[i] = smallLuma(frames[i], smallSize);
            }
        });
    } else if (!frames.empty()) {
        small[0] = smallLuma(frames[0], smallSize);
    }
    if (!hdr) {
        double best = sharpness(small[0]);
        for (int i = 1; i < frames.size(); ++i) {
            const double value = sharpness(small[i]);
            if (value > best) { best = value; report.referenceIndex = i; }
        }
    }
    const auto& base = frames[report.referenceIndex];
    const auto& gray = small[report.referenceIndex];
    std::vector<std::optional<AlignedFrame>> alignedSlots(frames.size());
    std::atomic<int> rejectedCount{0};
    cv::parallel_for_(cv::Range(0, static_cast<int>(frames.size())), [&](const cv::Range& range) {
        for (int i = range.start; i < range.end; ++i) {
            if (i == report.referenceIndex) continue;
            try {
                cv::Mat transform;
                // Strong geometric consensus is required even for blank or low-texture pages.
                if (!registerFrame(gray, small[i], transform)) {
                    rejectedCount.fetch_add(1, std::memory_order_relaxed);
                    continue;
                }
                cv::Mat warped, valid;
                cv::warpPerspective(small[i], warped, transform, smallSize, cv::INTER_LINEAR);
                cv::warpPerspective(cv::Mat(smallSize, CV_8U, cv::Scalar(255)), valid, transform, smallSize, cv::INTER_NEAREST);
                const float gain = photometricGain(gray, warped, valid);
                if (!std::isfinite(gain) || gain < 0.25f || gain > 4.f || (!hdr && (gain < 0.8f || gain > 1.25f))) {
                    rejectedCount.fetch_add(1, std::memory_order_relaxed);
                    continue;
                }
                cv::Mat mask(smallSize, CV_8U, cv::Scalar(0));
                for (int y = 0; y < smallSize.height; ++y) for (int x = 0; x < smallSize.width; ++x) {
                    const int a = gray.at<uint8_t>(y,x), b = warped.at<uint8_t>(y,x);
                    const bool clipped = hdr && (a <= 20 || a >= 235);
                    const float predicted = clipped ? std::clamp(b * gain, 0.f, 255.f) : b * gain;
                    if (valid.at<uint8_t>(y,x) && std::abs(predicted - a) <= 18.f) mask.at<uint8_t>(y,x) = 255;
                }
                // Erode disagreement boundaries so moving regions cannot bleed into neighbouring text.
                cv::erode(mask, mask, cv::Mat(), cv::Point(-1,-1), 1);
                if (cv::countNonZero(mask) < mask.total() * 0.7) {
                    rejectedCount.fetch_add(1, std::memory_order_relaxed);
                    continue;
                }
                // A nearest-neighbour binary mask becomes large square blocks at 50MP.
                // Feather confidence at analysis size and interpolate pixel centers below.
                cv::Mat confidence;
                mask.convertTo(confidence, CV_32F, 1. / 255.);
                cv::GaussianBlur(confidence, confidence, cv::Size(5,5), 1.2);
                // resize maps pixel centers: small=(full+0.5)*scale-0.5. Include its
                // offset when lifting rotation/scale/projective motion to sensor pixels.
                const double sx = smallSize.width / double(width), sy = smallSize.height / double(height);
                const cv::Mat toSmall = (cv::Mat_<double>(3,3) << sx,0,(sx-1)/2,
                    0,sy,(sy-1)/2, 0,0,1);
                cv::Mat full = toSmall.inv() * transform * toSmall;
                alignedSlots[i] = AlignedFrame{i, full.inv(), confidence, gain};
            } catch (const cv::Exception&) {
                rejectedCount.fetch_add(1, std::memory_order_relaxed);
            }
        }
    });
    report.rejectedFrames = rejectedCount.load(std::memory_order_relaxed);
    std::vector<AlignedFrame> aligned;
    aligned.reserve(frames.size());
    for (int i = 0; i < static_cast<int>(frames.size()); ++i) {
        if (alignedSlots[i].has_value()) {
            aligned.push_back(std::move(*alignedSlots[i]));
        }
    }
    const bool toneHdr = hdr && std::any_of(aligned.begin(), aligned.end(), [](const AlignedFrame& f) {
        return f.gain < 0.8f || f.gain > 1.25f;
    });
    if (!aligned.empty() && aligned.size() <= 3) {
        GpuYuvFrame gpuRef{base.y, base.u, base.v, width, height, base.colour};
        std::vector<GpuAlignedFrame> gpuAligned;
        gpuAligned.reserve(aligned.size());
        for (const auto& extra : aligned) {
            GpuAlignedFrame g;
            const auto& f = frames[extra.index];
            g.yuv = {f.y, f.u, f.v, f.width, f.height, f.colour};
            for (int c = 0; c < 3; ++c) {
                for (int r = 0; r < 3; ++r) {
                    g.invH[c * 3 + r] = static_cast<float>(extra.inverse.at<double>(r, c));
                }
            }
            g.motionMask = extra.motionMask;
            g.gain = extra.gain;
            gpuAligned.push_back(std::move(g));
        }
        if (fuseFramesGpu(gpuRef, gpuAligned, hdr, toneHdr, rotation, output, outputStride)) {
            report.usedFrames = 1 + static_cast<int>(aligned.size());
            report.hdrUsed = toneHdr;
            report.rejectedFrames = static_cast<int>(frames.size()) - report.usedFrames;
            return report;
        }
    }
    cv::Mat reference(height, width, CV_8UC4);
    convertYuv420ToRgbaParallel(base, reference);
    std::array<std::atomic<bool>,4> contributed{};
    cv::parallel_for_(cv::Range(0, height), [&](const cv::Range& rows) {
        for (int y = rows.start; y < rows.end; ++y) for (int x = 0; x < width; ++x) {
            const auto* original = reference.ptr<uint8_t>(y) + x * 4;
            // Keep sharp reference edges untouched in denoising mode. Small registration
            // residuals may be acceptable on paper, but averaging them softens thin text.
            bool preserveEdge = false;
            if (!hdr || (fusionLuma(original) > 12.f && fusionLuma(original) < 240.f)) {
                const float center = fusionLuma(original);
                const int nx[] = {std::max(0,x-1),std::min(width-1,x+1),x,x};
                const int ny[] = {y,y,std::max(0,y-1),std::min(height-1,y+1)};
                for (int n = 0; n < 4 && !preserveEdge; ++n) {
                    preserveEdge = std::abs(center - fusionLuma(reference.ptr<uint8_t>(ny[n]) + nx[n]*4)) > 32.f;
                }
            }
            const float baseLuma = fusionLuma(original);
            const float baseWeight = hdr ? referenceHdrWeight(baseLuma) : 1.f;
            std::array<float,3> sum{original[0] * baseWeight, original[1] * baseWeight, original[2] * baseWeight};
            float weight = baseWeight;
            const float mx = (x + 0.5f) * smallSize.width / width - 0.5f;
            const float my = (y + 0.5f) * smallSize.height / height - 0.5f;
            for (const auto& extra : aligned) {
                if (preserveEdge) break;
                const float confidence = sampleConfidence(extra.motionMask, mx, my);
                if (confidence <= 0.001f) continue;
                const auto& m = extra.inverse;
                const double z = m.at<double>(2,0)*x + m.at<double>(2,1)*y + m.at<double>(2,2);
                if (!std::isfinite(z) || std::abs(z) < 1e-8) continue;
                uint8_t pixel[4];
                if (!fusionSampleRgb(frames[extra.index],
                    (m.at<double>(0,0)*x + m.at<double>(0,1)*y + m.at<double>(0,2))/z,
                    (m.at<double>(1,0)*x + m.at<double>(1,1)*y + m.at<double>(1,2))/z, pixel)) continue;
                const float pixelConfidence = fusionPixelConfidence(original, pixel, extra.gain, hdr);
                const float addedWeight = (hdr ? exposureWeight(fusionLuma(pixel)) : 1.f) * confidence * pixelConfidence;
                if (addedWeight <= 0.001f) continue;
                // Match brightness before merging. Mixing the raw bracket brightnesses
                // made mask membership visible as bright/dark squares on the paper.
                for (int c = 0; c < 3; ++c) sum[c] += (hdr ? pixel[c] * extra.gain : std::clamp(pixel[c] * extra.gain, 0.f, 255.f)) * addedWeight;
                weight += addedWeight;
                if (!contributed[extra.index].load(std::memory_order_relaxed)) contributed[extra.index].store(true,std::memory_order_relaxed);
            }
            int dx = x, dy = y;
            if (rotation == 90) { dx = height - 1 - y; dy = x; }
            else if (rotation == 180) { dx = width - 1 - x; dy = height - 1 - y; }
            else if (rotation == 270) { dx = y; dy = width - 1 - x; }
            auto* dst = output + static_cast<size_t>(dy)*outputStride + static_cast<size_t>(dx)*4;
            for (int c = 0; c < 3; ++c) {
                const float value = sum[c] / weight;
                dst[c] = static_cast<uint8_t>(std::clamp(std::lround(toneHdr ? fusionHdrToneMap(value) : value), 0L, 255L));
            }
            dst[3] = 255;
        }
    }, 4);
    report.usedFrames = 1;
    for (const auto& value : contributed) if (value.load()) ++report.usedFrames;
    report.hdrUsed = toneHdr && std::any_of(aligned.begin(), aligned.end(), [&](const AlignedFrame& f) {
        return (f.gain < 0.8f || f.gain > 1.25f) && contributed[f.index].load();
    });
    if (toneHdr && !report.hdrUsed) report.usedFrames = 1;
    report.rejectedFrames = frames.size() - report.usedFrames;
    if (report.usedFrames == 1) {
        // A rejected merge must retain the untouched baseline, including its tone.
        convertYuv420ToRgba(base.y, base.u, base.v, width, height, width, 1,
            (width + 1) / 2, 1, (width + 1) / 2, 1, rotation, base.colour, output, outputStride);
    }
    return report;
}
