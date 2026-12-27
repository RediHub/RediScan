#include "enhance.h"

#include <algorithm>
#include <array>
#include <cmath>
#include <vector>

#include <opencv2/imgproc.hpp>

namespace {

constexpr double kClaheClipLimit = 2.0;
const cv::Size kClaheTileGrid(8, 8);
constexpr double kSauvolaK = 0.2;
constexpr double kSauvolaDynamicRange = 128.0; // R in the standard Sauvola formula, 8-bit images
constexpr double kSharpenAmount = 1.0; // unsharp mask strength — ORIGINAL mode only, see applyEnhance
constexpr double kSharpenSigma = 1.2; // small, stroke-width-scale radius — NOT resolution-proportional (see unsharpMask)
constexpr int kLumaDenoiseMax = 5; // flat-paper grain ceiling (|L - blur| <= 5): smooth toward blur
constexpr int kSharpenThreshold = 8; // edge-sharpen floor (|L - blur| > 8): sharpen real text/lines only

// Previously: bg = GaussianBlur(gray, sigma≈width/20); norm = clamp((gray/bg)*255, 0,255).
// Now estimate bg on a closed, reduced luminance image; target 240 with a soft highlight shoulder.
// Kills the shadow gradient cast by the user's own hand/phone — SPEC.md §5:
// "what makes a scan look scanned rather than photographed."
void illuminationNormalize(const cv::Mat& gray, cv::Mat& out) {
    // Only the illumination estimate is reduced. Text correction always reads
    // the original pixels; no reduced text image is resized into the saved page.
    constexpr int kBackgroundEdge = 512;
    const double scale = std::min(1.0, kBackgroundEdge / static_cast<double>(std::max(gray.cols, gray.rows)));
    const cv::Size smallSize(std::max(1, cvRound(gray.cols * scale)),
                             std::max(1, cvRound(gray.rows * scale)));
    cv::Mat small;
    cv::resize(gray, small, smallSize, 0, 0, cv::INTER_AREA);
    // Fill small dark text holes in the estimate, without touching text itself.
    cv::morphologyEx(small, small, cv::MORPH_CLOSE,
                     cv::getStructuringElement(cv::MORPH_RECT, cv::Size(3, 3)));
    small.convertTo(small, CV_32F);
    const double sigma = std::max(1.0, gray.cols / 20.0);
    cv::Mat bg;
    cv::GaussianBlur(small, bg, cv::Size(0, 0), sigma * small.cols / gray.cols,
                     sigma * small.rows / gray.rows);
    cv::max(bg, cv::Scalar(1.0), bg); // avoid divide-by-zero on a solid-black region

    // Interpolate the tiny float map row by row. Avoid full-page float images
    // (three of those alone cost ~600 MB for a 50MP page).
    std::vector<int> left(gray.cols), right(gray.cols);
    std::vector<float> weight(gray.cols);
    for (int x = 0; x < gray.cols; ++x) {
        const float position = std::clamp((x + 0.5f) * bg.cols / gray.cols - 0.5f,
                                          0.0f, static_cast<float>(bg.cols - 1));
        left[x] = static_cast<int>(position);
        right[x] = std::min(left[x] + 1, bg.cols - 1);
        weight[x] = position - left[x];
    }
    out.create(gray.size(), CV_8UC1); // also supports gray == out
    for (int y = 0; y < gray.rows; ++y) {
        const float position = std::clamp((y + 0.5f) * bg.rows / gray.rows - 0.5f,
                                          0.0f, static_cast<float>(bg.rows - 1));
        const int top = static_cast<int>(position);
        const float verticalWeight = position - top;
        const float* upper = bg.ptr<float>(top);
        const float* lower = bg.ptr<float>(std::min(top + 1, bg.rows - 1));
        const uchar* source = gray.ptr<uchar>(y);
        uchar* destination = out.ptr<uchar>(y);
        for (int x = 0; x < gray.cols; ++x) {
            const float a = upper[left[x]] + (upper[right[x]] - upper[left[x]]) * weight[x];
            const float b = lower[left[x]] + (lower[right[x]] - lower[left[x]]) * weight[x];
            const float background = a + (b - a) * verticalWeight;
            float corrected = source[x] * (240.0f / background);
            // Leave highlight headroom. A soft shoulder retains pale strokes
            // above the estimated paper level instead of clipping them to white.
            if (corrected > 240.0f) {
                const float excess = corrected - 240.0f;
                corrected = 240.0f + 15.0f * excess / (excess + 15.0f);
            }
            destination[x] = cv::saturate_cast<uchar>(corrected);
        }
    }
}

// Sauvola local threshold via integral images — O(1) per pixel regardless
// of window size, hand-rolled to avoid pulling in the ximgproc contrib
// module (SPEC.md §5). threshold = mean * (1 + k*(stddev/R - 1)); per-pixel
// local mean/stddev come from the integral image + squared-integral image.
void sauvolaThreshold(const cv::Mat& gray, cv::Mat& outBinary, int window, double k) {
    cv::Mat sum, sqsum;
    cv::integral(gray, sum, sqsum, CV_64F, CV_64F);

    outBinary.create(gray.size(), CV_8UC1);
    const int half = std::max(1, window / 2);
    const int rows = gray.rows;
    const int cols = gray.cols;

    for (int y = 0; y < rows; ++y) {
        const int y0 = std::max(0, y - half);
        const int y1 = std::min(rows - 1, y + half);
        const uchar* grayRow = gray.ptr<uchar>(y);
        uchar* outRow = outBinary.ptr<uchar>(y);

        for (int x = 0; x < cols; ++x) {
            const int x0 = std::max(0, x - half);
            const int x1 = std::min(cols - 1, x + half);
            const double area = static_cast<double>(x1 - x0 + 1) * (y1 - y0 + 1);

            const double sumVal = sum.at<double>(y1 + 1, x1 + 1) - sum.at<double>(y0, x1 + 1) -
                                   sum.at<double>(y1 + 1, x0) + sum.at<double>(y0, x0);
            const double sqsumVal = sqsum.at<double>(y1 + 1, x1 + 1) - sqsum.at<double>(y0, x1 + 1) -
                                     sqsum.at<double>(y1 + 1, x0) + sqsum.at<double>(y0, x0);

            const double mean = sumVal / area;
            const double variance = std::max(0.0, sqsumVal / area - mean * mean);
            const double stddev = std::sqrt(variance);

            const double threshold = mean * (1.0 + k * (stddev / kSauvolaDynamicRange - 1.0));
            outRow[x] = (grayRow[x] > threshold) ? 255 : 0;
        }
    }
}

// Document color uses a robust, low-resolution paper field only to estimate
// illumination. The original RGB pixels are multiplied by one shared gain;
// this retains colored ink and handwriting without CLAHE's local noise lift or
// a saturation boost. A capped gain limits amplification of sensor and
// show-through texture in deep shadows.
void documentColor(const cv::Mat& srcRgba, cv::Mat& dstRgba) {
    constexpr int kBackgroundEdge = 512;
    constexpr int kStripRows = 256;
    constexpr double kPaperTarget = 244.0;
    constexpr double kMinimumBackground = 36.0;
    constexpr double kMaximumGain = 2.0;
    constexpr int kPaperCloseSize = 5;

    const double scale = std::min(1.0, kBackgroundEdge /
        static_cast<double>(std::max(srcRgba.cols, srcRgba.rows)));
    const cv::Size smallSize(std::max(1, cvRound(srcRgba.cols * scale)),
                             std::max(1, cvRound(srcRgba.rows * scale)));
    cv::Mat smallRgba, smallLuma;
    cv::resize(srcRgba, smallRgba, smallSize, 0, 0, cv::INTER_AREA);
    cv::cvtColor(smallRgba, smallLuma, cv::COLOR_RGBA2GRAY);
    cv::morphologyEx(smallLuma, smallLuma, cv::MORPH_CLOSE,
        cv::getStructuringElement(cv::MORPH_RECT, cv::Size(kPaperCloseSize, kPaperCloseSize)));
    smallLuma.convertTo(smallLuma, CV_32F);

    // A broad blur removes residual text/back-print from the estimate. Since
    // only this small illumination field is blurred, fine strokes stay intact.
    const double sigma = std::max(1.0, smallSize.width / 24.0);
    cv::Mat background;
    cv::GaussianBlur(smallLuma, background, cv::Size(0, 0), sigma,
                     sigma * smallSize.height / smallSize.width);
    cv::max(background, cv::Scalar(kMinimumBackground), background);

    // Precompute horizontal interpolation once; only the background map is
    // interpolated. Pixel work remains row-bounded with no full-size float RGB.
    std::vector<int> left(srcRgba.cols), right(srcRgba.cols);
    std::vector<float> horizontalWeight(srcRgba.cols);
    for (int x = 0; x < srcRgba.cols; ++x) {
        const float position = std::clamp((x + 0.5f) * background.cols / srcRgba.cols - 0.5f,
                                          0.0f, static_cast<float>(background.cols - 1));
        left[x] = static_cast<int>(position);
        right[x] = std::min(left[x] + 1, background.cols - 1);
        horizontalWeight[x] = position - left[x];
    }

    dstRgba.create(srcRgba.size(), srcRgba.type());
    for (int row = 0; row < srcRgba.rows; row += kStripRows) {
        const int end = std::min(row + kStripRows, srcRgba.rows);
        for (int y = row; y < end; ++y) {
            const float position = std::clamp((y + 0.5f) * background.rows / srcRgba.rows - 0.5f,
                                              0.0f, static_cast<float>(background.rows - 1));
            const int top = static_cast<int>(position);
            const int bottom = std::min(top + 1, background.rows - 1);
            const float verticalWeight = position - top;
            const float* upper = background.ptr<float>(top);
            const float* lower = background.ptr<float>(bottom);
            const cv::Vec4b* source = srcRgba.ptr<cv::Vec4b>(y);
            cv::Vec4b* destination = dstRgba.ptr<cv::Vec4b>(y);
            for (int x = 0; x < srcRgba.cols; ++x) {
                const float a = upper[left[x]] +
                    (upper[right[x]] - upper[left[x]]) * horizontalWeight[x];
                const float b = lower[left[x]] +
                    (lower[right[x]] - lower[left[x]]) * horizontalWeight[x];
                const float paper = a + (b - a) * verticalWeight;
                const float gain = std::clamp(static_cast<float>(kPaperTarget) /
                    std::max(paper, static_cast<float>(kMinimumBackground)),
                    0.75f, static_cast<float>(kMaximumGain));
                for (int channel = 0; channel < 3; ++channel) {
                    const float corrected = source[x][channel] * gain;
                    // Keep headroom for colored ink and white paper highlights.
                    const float mapped = corrected <= 245.0f ? corrected :
                        245.0f + 10.0f * (corrected - 245.0f) / (corrected - 235.0f);
                    destination[x][channel] = cv::saturate_cast<uchar>(mapped);
                }
                destination[x][3] = source[x][3];
            }
        }
    }
}

// Independently implemented paper-relative color cleanup. Only the small paper
// field is smoothed; every saved text pixel is read at its original resolution.
void cleanDocument(const cv::Mat& source, cv::Mat& destination) {
    const int cell = std::max(16, static_cast<int>(std::sqrt(
        static_cast<double>(source.total()) / 8000.0)));
    const int cols = (source.cols + cell - 1) / cell;
    const int rows = (source.rows + cell - 1) / cell;
    cv::Mat paper(rows, cols, CV_8UC3);
    for (int gy = 0; gy < rows; ++gy) {
        auto* output = paper.ptr<cv::Vec3b>(gy);
        const int y0 = gy * cell, y1 = std::min(y0 + cell, source.rows);
        for (int gx = 0; gx < cols; ++gx) {
            const int x0 = gx * cell, x1 = std::min(x0 + cell, source.cols);
            std::array<std::array<int, 256>, 3> hist{};
            int count = 0;
            // Bound estimation work on large pages; distribute samples over the
            // cell rather than repeatedly sampling one text line or column.
            const int ny = std::min(24, y1 - y0), nx = std::min(24, x1 - x0);
            for (int sy = 0; sy < ny; ++sy) {
                const int y = y0 + (2 * sy + 1) * (y1 - y0) / (2 * ny);
                const auto* input = source.ptr<cv::Vec4b>(y);
                for (int sx = 0; sx < nx; ++sx) {
                    const int x = x0 + (2 * sx + 1) * (x1 - x0) / (2 * nx);
                    for (int c = 0; c < 3; ++c) ++hist[c][input[x][c]];
                    ++count;
                }
            }
            for (int c = 0; c < 3; ++c) {
                // Upper quantile excludes thin writing without depending on an
                // exact histogram peak in noisy/shaded paper.
                const int target = std::max(1, (count * 3 + 4) / 5);
                int accumulated = 0, value = 0;
                for (; value < 255; ++value) {
                    accumulated += hist[c][value];
                    if (accumulated >= target) break;
                }
                output[gx][c] = static_cast<uchar>(value);
            }
        }
    }
    // Remove small dark text/table regions from the paper field before smoothing.
    // Replicated borders also handle one-pixel/one-row images deterministically.
    cv::morphologyEx(paper, paper, cv::MORPH_CLOSE,
        cv::getStructuringElement(cv::MORPH_RECT, cv::Size(5, 5)),
        cv::Point(-1, -1), 1, cv::BORDER_REPLICATE);
    cv::GaussianBlur(paper, paper, cv::Size(9, 9), 0, 0, cv::BORDER_REPLICATE);

    // Two smooth, monotonic curves: clean paper and preserve coherent pale ink.
    // The latter is selected by local stroke support, never by blurring text.
    static const auto tones = [] {
        std::array<std::array<std::array<uchar, 256>, 256>, 2> table{};
        for (int background = 0; background < 256; ++background) {
            for (int value = 0; value < 256; ++value) {
                const float deficit = std::max(0.0f, 1.0f - value /
                    static_cast<float>(std::max(36, background)));
                const float ink = 0.9f * deficit;
                const float separated = std::max(0.0f, deficit - 0.06f);
                const float clean = 0.04f * deficit +
                    1.95f * separated * separated / (separated + 0.045f);
                // Clip the lowest 20 output levels to black and paper levels >=250 to white.
                // Keep the pale-ink curve separate so supported pencil is still visible.
                const float contrast = (255.0f * (1.0f - clean) - 20.0f) * (255.0f / 230.0f);
                table[0][background][value] = cv::saturate_cast<uchar>(contrast);
                table[1][background][value] = cv::saturate_cast<uchar>(255.0f * (1.0f - ink));
            }
        }
        return table;
    }();
    std::vector<int> left(source.cols), right(source.cols);
    std::vector<float> weight(source.cols);
    for (int x = 0; x < source.cols; ++x) {
        const float p = std::clamp((x + 0.5f) * cols / source.cols - 0.5f,
                                   0.0f, static_cast<float>(cols - 1));
        left[x] = static_cast<int>(p);
        right[x] = std::min(left[x] + 1, cols - 1);
        weight[x] = p - left[x];
    }
    destination.create(source.size(), source.type());
    // Each worker filters only a small strip with an eight-row halo. Bilateral
    // luminance cleanup retains strong edges; the pale-stroke guide below
    // keeps supported faint writing from being averaged into its background.
    // RGB sums guide neutral-area chroma suppression, not text resampling.
    constexpr int kRows = 64, kHalo = 8, kColorWindow = 17;
    const int strips = (source.rows + kRows - 1) / kRows;
    cv::parallel_for_(cv::Range(0, strips), [&](const cv::Range& range) {
      for (int strip = range.start; strip < range.end; ++strip) {
        const int begin = strip * kRows, end = std::min(begin + kRows, source.rows);
        const int haloBegin = std::max(0, begin - kHalo), haloEnd = std::min(source.rows, end + kHalo);
        const cv::Mat inputStrip = source.rowRange(haloBegin, haloEnd);
        cv::Mat gray, filtered, sums, dx, dy, edges;
        cv::cvtColor(inputStrip, gray, cv::COLOR_RGBA2GRAY);
        cv::bilateralFilter(gray, filtered, 7, 35.0, 3.0, cv::BORDER_REPLICATE);
        // Expand strong edge support to stroke centers/antialiased borders.
        // Those pixels retain their original luminance; flat fill grain is smoothed.
        cv::Sobel(gray, dx, CV_16S, 1, 0, 3, 1, 0, cv::BORDER_REPLICATE);
        cv::Sobel(gray, dy, CV_16S, 0, 1, 3, 1, 0, cv::BORDER_REPLICATE);
        cv::convertScaleAbs(dx, dx);
        cv::convertScaleAbs(dy, dy);
        cv::max(dx, dy, edges);
        cv::dilate(edges, edges, cv::getStructuringElement(cv::MORPH_RECT, cv::Size(3, 3)),
                   cv::Point(-1, -1), 1, cv::BORDER_REPLICATE);
        cv::boxFilter(inputStrip, sums, CV_32S, cv::Size(kColorWindow, kColorWindow), cv::Point(-1, -1),
                      false, cv::BORDER_REPLICATE | cv::BORDER_ISOLATED);
        for (int y = begin; y < end; ++y) {
            const float p = std::clamp((y + 0.5f) * rows / source.rows - 0.5f,
                                       0.0f, static_cast<float>(rows - 1));
            const int top = static_cast<int>(p), bottom = std::min(top + 1, rows - 1);
            const float wy = p - top;
            const auto* upper = paper.ptr<cv::Vec3b>(top);
            const auto* lower = paper.ptr<cv::Vec3b>(bottom);
            const auto* input = source.ptr<cv::Vec4b>(y);
            const auto* local = sums.ptr<cv::Vec4i>(y - haloBegin);
            const auto* originalLuma = gray.ptr<uchar>(y - haloBegin);
            const auto* cleanLuma = filtered.ptr<uchar>(y - haloBegin);
            const auto* edge = edges.ptr<uchar>(y - haloBegin);
            auto* output = destination.ptr<cv::Vec4b>(y);
            for (int x = 0; x < source.cols; ++x) {
                int backgrounds[3];
                for (int c = 0; c < 3; ++c) {
                    const float a = upper[left[x]][c] +
                        (upper[right[x]][c] - upper[left[x]][c]) * weight[x];
                    const float b = lower[left[x]][c] +
                        (lower[right[x]][c] - lower[left[x]][c]) * weight[x];
                    const int background = std::clamp(cvRound(a + (b - a) * wy), 0, 255);
                    backgrounds[c] = background;
                }
                // Faint single-pixel writing has similar dark neighbours along
                // its stroke; isolated grain usually does not. Check opposite
                // pairs at distances one and two (also covers slanted strokes).
                const auto luma = [](const cv::Vec4b& p) {
                    return (p[0] + 2 * p[1] + p[2] + 2) / 4;
                };
                const int value = luma(input[x]);
                const int estimated = (backgrounds[0] + 2 * backgrounds[1] + backgrounds[2] + 2) / 4;
                const int difference = estimated - value;
                bool stroke = false, paleStroke = false;
                const auto supportsLine = [&](int dx, int dy) {
                    const int px = -dy, py = dx;
                    if (x - dx < 0 || x - dx >= source.cols || x + dx < 0 || x + dx >= source.cols ||
                        y - dy < 0 || y - dy >= source.rows || y + dy < 0 || y + dy >= source.rows ||
                        x - px < 0 || x - px >= source.cols || x + px < 0 || x + px >= source.cols ||
                        y - py < 0 || y - py >= source.rows || y + py < 0 || y + py >= source.rows) return false;
                    const int a = luma(source.ptr<cv::Vec4b>(y - dy)[x - dx]);
                    const int b = luma(source.ptr<cv::Vec4b>(y + dy)[x + dx]);
                    const int sideA = luma(source.ptr<cv::Vec4b>(y - py)[x - px]);
                    const int sideB = luma(source.ptr<cv::Vec4b>(y + py)[x + px]);
                    return std::abs(a - value) <= 4 && std::abs(b - value) <= 4 &&
                           sideA >= value + 4 && sideB >= value + 4;
                };
                if (difference > 4 && difference < std::max(12, estimated / 2)) {
                    for (int distance : {1, 2}) {
                        for (const auto& direction : {cv::Point(1, 0), cv::Point(0, 1),
                                                      cv::Point(1, 1), cv::Point(1, -1)}) {
                            if (supportsLine(direction.x * distance, direction.y * distance)) {
                                stroke = true;
                                // Longer support distinguishes writing from small paper flecks.
                                // Short/curved strokes still retain reduced contrast below.
                                paleStroke = supportsLine(direction.x * 3, direction.y * 3);
                                if (paleStroke) break;
                            }
                        }
                        if (paleStroke) break;
                    }
                }
                const int gradient = edge[x];
                const float smoothWeight = 1.0f - std::clamp((gradient - 128.0f) / 64.0f, 0.0f, 1.0f);
                const int lumaChange = stroke ? 0 : cvRound((cleanLuma[x] - originalLuma[x]) * smoothWeight);
                float localColor[3];
                for (int c = 0; c < 3; ++c) {
                    const int cleaned = std::clamp(input[x][c] + lumaChange, 0, 255);
                    output[x][c] = tones[0][backgrounds[c]][cleaned];
                    if (stroke) {
                        const int pale = tones[1][backgrounds[c]][input[x][c]];
                        // Retain at least five levels of contrast for locally supported short marks.
                        const int retained = paleStroke ? pale : std::min(250, (pale + 256) / 2);
                        output[x][c] = std::min(output[x][c], static_cast<uchar>(retained));
                    }
                    localColor[c] = local[x][c] * (255.0f / (kColorWindow * kColorWindow)) /
                        static_cast<float>(std::max(36, backgrounds[c]));
                }
                const float spread = std::max({localColor[0], localColor[1], localColor[2]}) -
                                     std::min({localColor[0], localColor[1], localColor[2]});
                // Near-neutral neighborhoods lose random colored flecks.
                // Consistent pen/highlighter color retains its chroma.
                float colorWeight = std::clamp((spread - 6.0f) / 18.0f, 0.0f, 1.0f);
                // A wide color guide rejects correlated YUV/JPEG color grain,
                // but dilutes narrow pen strokes. Restore their chroma when
                // opposite samples have the same color, independent of luma.
                const int sourceSpread = std::max({input[x][0], input[x][1], input[x][2]}) -
                                         std::min({input[x][0], input[x][1], input[x][2]});
                if (colorWeight < 1.0f && sourceSpread > 40) {
                    for (const auto& direction : {cv::Point(3, 0), cv::Point(0, 3),
                                                  cv::Point(3, 3), cv::Point(3, -3)}) {
                        const int dx = direction.x, dy = direction.y;
                        if (x - dx < 0 || x - dx >= source.cols || x + dx < 0 || x + dx >= source.cols ||
                            y - dy < 0 || y - dy >= source.rows || y + dy < 0 || y + dy >= source.rows) continue;
                        const auto& a = source.ptr<cv::Vec4b>(y - dy)[x - dx];
                        const auto& b = source.ptr<cv::Vec4b>(y + dy)[x + dx];
                        const int lumaA = luma(a), lumaB = luma(b);
                        bool matches = true;
                        for (int c = 0; c < 3; ++c) {
                            const int chroma = input[x][c] - value;
                            matches &= std::abs((a[c] - lumaA) - chroma) <= 8 &&
                                       std::abs((b[c] - lumaB) - chroma) <= 8;
                        }
                        if (matches) { colorWeight = 1.0f; break; }
                    }
                }
                if (colorWeight < 1.0f) {
                    const int neutral = luma(output[x]);
                    for (int c = 0; c < 3; ++c)
                        output[x][c] = cv::saturate_cast<uchar>(neutral + (output[x][c] - neutral) * colorWeight);
                }
                output[x][3] = input[x][3];
            }
        }
      }
    }, 4.0);
}

// Classic unsharp mask on L only (Lab) — avoids the color fringing a
// per-channel RGB sharpen would introduce. This is the HAL-side sharpening
// stock camera apps apply that our capture path never got, since
// warpPerspective's INTER_CUBIC resample softens edges and ORIGINAL mode
// previously just copied pixels through untouched.
void unsharpMask(cv::Mat& rgba) {
    cv::Mat rgb;
    cv::cvtColor(rgba, rgb, cv::COLOR_RGBA2RGB);
    cv::Mat lab;
    cv::cvtColor(rgb, lab, cv::COLOR_RGB2Lab);

    std::vector<cv::Mat> channels;
    cv::split(lab, channels);

    // Fixed, small radius — a page's text stroke width doesn't scale with the
    // photo's pixel dimensions the way a scene's macro contrast does. The old
    // cols/500 formula (~5px+ at these resolutions) blurred at a scale far
    // wider than a letter stroke, so the unsharp mask fought page-level
    // shading instead of resolving fine text edges — confirmed via a direct
    // raw-capture-vs-final-output crop comparison that text was measurably
    // softer post-warp despite this "fix" already being active.
    cv::Mat blurred;
    cv::GaussianBlur(channels[0], blurred, cv::Size(0, 0), kSharpenSigma);
    // Edge-preserving luminance coring: smooths flat-paper grain (|diff| <= 5), transitions
    // smoothly across 5..8, and sharpens real text strokes/barcodes (|diff| > 8).
    for (int y = 0; y < channels[0].rows; ++y) {
        uchar* lRow = channels[0].ptr<uchar>(y);
        const uchar* bRow = blurred.ptr<uchar>(y);
        for (int x = 0; x < channels[0].cols; ++x) {
            const int l = lRow[x];
            const int b = bRow[x];
            const int diff = l - b;
            const int adiff = std::abs(diff);
            if (adiff <= kLumaDenoiseMax) {
                lRow[x] = cv::saturate_cast<uchar>(b + (diff / 4));
            } else if (adiff < kSharpenThreshold) {
                const float t = static_cast<float>(adiff - kLumaDenoiseMax) /
                    static_cast<float>(kSharpenThreshold - kLumaDenoiseMax);
                const float keep = 0.25f + 0.75f * t;
                lRow[x] = cv::saturate_cast<uchar>(b + static_cast<int>(std::lround(diff * keep)));
            } else if (diff > kSharpenThreshold) {
                lRow[x] = cv::saturate_cast<uchar>(l + static_cast<int>(kSharpenAmount * (diff - kSharpenThreshold)));
            } else if (diff < -kSharpenThreshold) {
                lRow[x] = cv::saturate_cast<uchar>(l + static_cast<int>(kSharpenAmount * (diff + kSharpenThreshold)));
            }
        }
    }

    // Chroma-only 5x5 median denoise on Lab a/b: removes high-ISO color speckle on blank paper
    // while preserving sharp color boundaries and touching zero luminance sharpness.
    cv::medianBlur(channels[1], channels[1], 5);
    cv::medianBlur(channels[2], channels[2], 5);

    cv::merge(channels, lab);
    cv::Mat rgbOut;
    cv::cvtColor(lab, rgbOut, cv::COLOR_Lab2RGB);
    cv::cvtColor(rgbOut, rgba, cv::COLOR_RGB2RGBA);
}

// Gentle, monotonic, edge-safe near-white paper snap: flattens invisible +/-2..3
// paper grain above 246 with low chroma spread to pure 255 so DCT/HEVC blocks
// compress to ~0 bytes without harming anti-aliased text or colored ink/highlights.
void snapNearWhitePaper(cv::Mat& rgba) {
    for (int y = 0; y < rgba.rows; ++y) {
        cv::Vec4b* row = rgba.ptr<cv::Vec4b>(y);
        for (int x = 0; x < rgba.cols; ++x) {
            const int r = row[x][0];
            const int g = row[x][1];
            const int b = row[x][2];
            const int minC = std::min({r, g, b});
            if (minC <= 246) continue;
            const int maxC = std::max({r, g, b});
            const int spread = maxC - minC;
            if (spread >= 10) continue;
            const float lumaWeight = std::clamp((minC - 246) / 5.0f, 0.0f, 1.0f);
            const float chromaWeight = std::clamp((10 - spread) / 4.0f, 0.0f, 1.0f);
            const float w = lumaWeight * chromaWeight;
            if (w <= 0.0f) continue;
            for (int c = 0; c < 3; ++c) {
                row[x][c] = cv::saturate_cast<uchar>(
                    static_cast<int>(std::lround(row[x][c] + w * (255 - row[x][c]))));
            }
        }
    }
}

} // namespace

bool applyEnhance(const cv::Mat& srcRgba, cv::Mat& dstRgba, EnhanceMode mode) {
    if (srcRgba.empty() || srcRgba.type() != CV_8UC4) {
        return false;
    }

    if (mode == EnhanceMode::kOriginal) {
        // Keep the same luminance-only sharpening, but bound its RGB/Lab/channel
        // scratch buffers to strips instead of duplicating a 50MP image repeatedly.
        // Sigma 1.2's automatic 8-bit Gaussian kernel is 9x9 (four-pixel halo).
        // Each strip reads the immutable original; overlapping halos are discarded,
        // so no sharpened neighbour feeds the next strip and no seams are introduced.
        dstRgba.create(srcRgba.size(), srcRgba.type());
        constexpr int kStripRows = 256;
        constexpr int kHalo = 4;
        for (int row = 0; row < srcRgba.rows; row += kStripRows) {
            const int bottom = std::min(row + kStripRows, srcRgba.rows);
            const int begin = std::max(0, row - kHalo);
            const int end = std::min(srcRgba.rows, bottom + kHalo);
            cv::Mat strip = srcRgba.rowRange(begin, end).clone();
            unsharpMask(strip);
            strip.rowRange(row - begin, bottom - begin).copyTo(dstRgba.rowRange(row, bottom));
        }
        return true;
    }

    const int window = std::max(15, srcRgba.cols / 40);

    switch (mode) {
        case EnhanceMode::kBlackAndWhite: {
            cv::Mat gray;
            cv::cvtColor(srcRgba, gray, cv::COLOR_RGBA2GRAY);
            cv::Mat binary;
            sauvolaThreshold(gray, binary, window, kSauvolaK);
            cv::cvtColor(binary, dstRgba, cv::COLOR_GRAY2RGBA);
            return true;
        }
        case EnhanceMode::kGrayscale: {
            cv::Mat gray;
            cv::cvtColor(srcRgba, gray, cv::COLOR_RGBA2GRAY);
            illuminationNormalize(gray, gray);
            cv::Mat clahed;
            cv::createCLAHE(kClaheClipLimit, kClaheTileGrid)->apply(gray, clahed);
            gray.release();
            cv::cvtColor(clahed, dstRgba, cv::COLOR_GRAY2RGBA);
            return true;
        }
        case EnhanceMode::kMagicColor: {
            documentColor(srcRgba, dstRgba);
            snapNearWhitePaper(dstRgba);
            return true;
        }
        case EnhanceMode::kCleanDocument: {
            cleanDocument(srcRgba, dstRgba);
            snapNearWhitePaper(dstRgba);
            return true;
        }
        default:
            return false;
    }
}
