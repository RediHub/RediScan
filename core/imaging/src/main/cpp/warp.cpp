#include "warp.h"
#include "gpu_warp.h"

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <opencv2/geometry.hpp>  // getPerspectiveTransform (OpenCV 5 module split)
#include <opencv2/imgproc.hpp>   // warpPerspective, erode, dilate

namespace {

bool tryExactCropFastPath(const cv::Mat& src, const cv::Point2f srcCorners[4], cv::Mat& dst) {
    const cv::Point2f& tl = srcCorners[0];
    const cv::Point2f& tr = srcCorners[1];
    const cv::Point2f& br = srcCorners[2];
    const cv::Point2f& bl = srcCorners[3];

    if (!std::isfinite(tl.x) || !std::isfinite(tl.y) ||
        !std::isfinite(tr.x) || !std::isfinite(tr.y) ||
        !std::isfinite(br.x) || !std::isfinite(br.y) ||
        !std::isfinite(bl.x) || !std::isfinite(bl.y)) {
        return false;
    }

    if (std::abs(tl.x - bl.x) >= 0.25f ||
        std::abs(tr.x - br.x) >= 0.25f ||
        std::abs(tl.y - tr.y) >= 0.25f ||
        std::abs(bl.y - br.y) >= 0.25f ||
        tl.x >= tr.x ||
        tl.y >= bl.y) {
        return false;
    }

    const int64_t x0 = std::llround(static_cast<double>(tl.x));
    const int64_t y0 = std::llround(static_cast<double>(tl.y));
    const int64_t cropW = std::llround(static_cast<double>(tr.x) - static_cast<double>(tl.x));
    const int64_t cropH = std::llround(static_cast<double>(bl.y) - static_cast<double>(tl.y));
    if (x0 < 0 || y0 < 0 || cropW <= 0 || cropH <= 0) return false;
    if (dst.cols != cropW && dst.cols != cropW + 1) return false;
    if (dst.rows != cropH && dst.rows != cropH + 1) return false;
    if (x0 + static_cast<int64_t>(dst.cols) > static_cast<int64_t>(src.cols) ||
        y0 + static_cast<int64_t>(dst.rows) > static_cast<int64_t>(src.rows)) {
        return false;
    }

    src(cv::Rect(static_cast<int>(x0), static_cast<int>(y0), dst.cols, dst.rows)).copyTo(dst);
    return true;
}

} // namespace

bool warpDocument(const cv::Mat& src, const cv::Point2f srcCorners[4], cv::Mat& dst) {
    if (src.empty() || dst.empty()) {
        return false;
    }

    if (tryExactCropFastPath(src, srcCorners, dst)) {
        return true;
    }

    if (warpDocumentGpuEwa(src, srcCorners, dst)) {
        return true;
    }

    const cv::Point2f dstCorners[4] = {
        {0.f, 0.f},
        {static_cast<float>(dst.cols - 1), 0.f},
        {static_cast<float>(dst.cols - 1), static_cast<float>(dst.rows - 1)},
        {0.f, static_cast<float>(dst.rows - 1)},
    };

    const cv::Mat transform = cv::getPerspectiveTransform(srcCorners, dstCorners);

    if (src.type() == CV_8UC4 && dst.type() == CV_8UC4) {
        cv::Mat srcRgb;
        cv::cvtColor(src, srcRgb, cv::COLOR_RGBA2RGB);

        cv::Mat lanczosRgb;
        cv::warpPerspective(srcRgb, lanczosRgb, transform, dst.size(), cv::INTER_LANCZOS4, cv::BORDER_REPLICATE);

        cv::Mat linearRgb;
        cv::warpPerspective(srcRgb, linearRgb, transform, dst.size(), cv::INTER_LINEAR, cv::BORDER_REPLICATE);

        const cv::Mat kernel = cv::getStructuringElement(cv::MORPH_RECT, cv::Size(3, 3));
        cv::Mat minRgb, maxRgb;
        cv::erode(linearRgb, minRgb, kernel, cv::Point(-1, -1), 1, cv::BORDER_REPLICATE);
        cv::dilate(linearRgb, maxRgb, kernel, cv::Point(-1, -1), 1, cv::BORDER_REPLICATE);

        cv::Mat clampedRgb;
        cv::max(lanczosRgb, minRgb, clampedRgb);
        cv::min(clampedRgb, maxRgb, clampedRgb);

        cv::cvtColor(clampedRgb, dst, cv::COLOR_RGB2RGBA);
        return true;
    }

    cv::warpPerspective(src, dst, transform, dst.size(), cv::INTER_LANCZOS4, cv::BORDER_REPLICATE);
    return true;
}
