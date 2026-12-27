// Host regression and benchmark: g++ -std=c++17 -O2 -I/usr/include/opencv5
// enhance_detail_test.cpp -lopencv_imgproc -lopencv_core -o enhance_detail_test
#include "../../main/cpp/enhance.cpp"
#include <chrono>
#include <iostream>
#include <stdexcept>
#include <string>

void require(bool ok, const char* message) {
    if (!ok) throw std::runtime_error(message);
}

double luma(const cv::Vec4b& pixel) {
    return 0.299 * pixel[0] + 0.587 * pixel[1] + 0.114 * pixel[2];
}

double patchStdDev(const cv::Mat& image, cv::Rect area) {
    cv::Scalar mean, deviation;
    cv::meanStdDev(image(area), mean, deviation);
    return deviation[0];
}

cv::Mat shadowPage(cv::Size size) {
    cv::Mat page(size, CV_8UC4);
    for (int y = 0; y < size.height; ++y) {
        auto* row = page.ptr<cv::Vec4b>(y);
        for (int x = 0; x < size.width; ++x) {
            const int paper = 125 + 115 * x / std::max(1, size.width - 1);
            row[x] = cv::Vec4b(paper, paper, paper, 255);
        }
    }
    // Single-pixel strokes, including faint ink, cross the 256-row strip boundary.
    for (int x : {100, 300, 700, 900}) {
        for (int y = 64; y < size.height - 64; ++y) {
            auto& pixel = page.at<cv::Vec4b>(y, x);
            for (int channel = 0; channel < 3; ++channel) pixel[channel] -= (x == 300 || x == 900) ? 10 : 65;
        }
    }
    return page;
}

void regressions() {
    cv::RNG random(71);
    for (auto size : {cv::Size(1, 1), cv::Size(1, 777), cv::Size(777, 1),
                      cv::Size(7, 9), cv::Size(319, 257), cv::Size(1025, 769)}) {
        cv::Mat backing(size.height + 2, size.width + 6, CV_8UC4);
        random.fill(backing, cv::RNG::UNIFORM, 0, 256);
        const cv::Mat input = backing(cv::Rect(3, 1, size.width, size.height));
        const cv::Mat original = input.clone();
        for (auto mode : {EnhanceMode::kGrayscale, EnhanceMode::kMagicColor}) {
            cv::Mat output;
            require(applyEnhance(input, output, mode), "enhancement rejected valid strided input");
            require(output.size() == input.size() && output.type() == input.type(), "saved dimensions changed");
            require(cv::norm(input, original, cv::NORM_INF) == 0, "source pixels mutated");
        }
        cv::Mat gray;
        cv::cvtColor(input, gray, cv::COLOR_RGBA2GRAY);
        cv::Mat expected;
        illuminationNormalize(gray, expected);
        illuminationNormalize(gray, gray);
        require(cv::norm(gray, expected, cv::NORM_INF) == 0, "in-place normalization differs");
    }
    for (int level : {0, 1, 128, 255}) {
        cv::Mat gray(17, 19, CV_8UC1, cv::Scalar(level));
        illuminationNormalize(gray, gray);
        if (level == 0) require(cv::countNonZero(gray) == 0, "black input no longer black");
        require(cv::checkRange(gray), "invalid normalized pixels");
    }
    const auto page = shadowPage(cv::Size(1025, 777));
    for (auto mode : {EnhanceMode::kGrayscale, EnhanceMode::kMagicColor}) {
        cv::Mat output;
        require(applyEnhance(page, output, mode), "shadow enhancement failed");
        const int beforeGap = page.at<cv::Vec4b>(128, 980)[0] - page.at<cv::Vec4b>(128, 40)[0];
        const int afterGap = output.at<cv::Vec4b>(128, 980)[0] - output.at<cv::Vec4b>(128, 40)[0];
        require(std::abs(afterGap) < beforeGap / 2, "shadow gradient not reduced");
        for (int x : {100, 300, 700, 900}) {
            for (int y : {128, 255, 256, 257, 512}) {
                const int contrast = output.at<cv::Vec4b>(y, x + 2)[0] - output.at<cv::Vec4b>(y, x)[0];
                require(contrast >= (x == 300 || x == 900 ? 5 : 30), "thin or pale stroke lost");
            }
        }
        // Color conversion strips must not add a jump to an otherwise uniform vertical stroke.
        require(std::abs(output.at<cv::Vec4b>(255, 300)[0] - output.at<cv::Vec4b>(256, 300)[0]) <= 1,
                "color strip boundary seam");
    }

    // Document color must flatten page lighting without CLAHE-like noise lift,
    // while preserving narrow black writing and colored pen hue.
    cv::Mat coloredPage(320, 480, CV_8UC4);
    cv::RNG pageNoise(41);
    for (int y = 0; y < coloredPage.rows; ++y) {
        auto* row = coloredPage.ptr<cv::Vec4b>(y);
        for (int x = 0; x < coloredPage.cols; ++x) {
            const int paper = 125 + 105 * x / (coloredPage.cols - 1);
            const int noise = x >= 250 && x <= 300 && y >= 80 && y <= 230
                ? pageNoise.uniform(-5, 6) : 0;
            const int showThrough = x == 335 && y >= 120 && y <= 200 ? 14 : 0;
            row[x] = cv::Vec4b(paper + noise - showThrough, paper + noise - showThrough,
                               paper + noise - showThrough, 255);
        }
    }
    for (int y = 50; y < 270; ++y) {
        coloredPage.at<cv::Vec4b>(y, 42) = cv::Vec4b(28, 28, 28, 255);
        coloredPage.at<cv::Vec4b>(y, 438) = cv::Vec4b(28, 28, 28, 255);
        coloredPage.at<cv::Vec4b>(y, 70) = cv::Vec4b(35, 75, 145, 255);
        coloredPage.at<cv::Vec4b>(y, 410) = cv::Vec4b(35, 75, 145, 255);
    }
    const double brightBefore = cv::mean(coloredPage(cv::Rect(0, 40, 16, 240)))[0];
    const double darkBefore = cv::mean(coloredPage(cv::Rect(464, 40, 16, 240)))[0];
    const double paperNoiseBefore = patchStdDev(coloredPage, cv::Rect(260, 100, 24, 80));
    cv::Mat coloredOutput;
    require(applyEnhance(coloredPage, coloredOutput, EnhanceMode::kMagicColor), "document color failed");
    const double brightAfter = cv::mean(coloredOutput(cv::Rect(0, 40, 16, 240)))[0];
    const double darkAfter = cv::mean(coloredOutput(cv::Rect(464, 40, 16, 240)))[0];
    const double paperNoiseAfter = patchStdDev(coloredOutput, cv::Rect(260, 100, 24, 80));
    require(std::abs(brightAfter - darkAfter) < std::abs(brightBefore - darkBefore) * 0.55,
            "document color left a strong page shadow");
    require(paperNoiseAfter <= paperNoiseBefore * 1.8 + 1.0,
            "document color amplified paper noise");
    for (int x : {42, 438}) {
        const auto paper = coloredOutput.at<cv::Vec4b>(150, x + (x < 200 ? 3 : -3));
        const auto ink = coloredOutput.at<cv::Vec4b>(150, x);
        require(luma(paper) - luma(ink) > 24, "document color lost thin black handwriting");
    }
    for (int x : {70, 410}) {
        const auto paper = coloredOutput.at<cv::Vec4b>(150, x + (x < 200 ? 3 : -3));
        const auto ink = coloredOutput.at<cv::Vec4b>(150, x);
        require(ink[2] > ink[1] + 20, "document color shifted colored pen hue");
        require(luma(paper) - luma(ink) > 22, "document color lost colored handwriting contrast");
    }
    const double showThroughBefore = 14.0;
    const double showThroughAfter = luma(coloredOutput.at<cv::Vec4b>(150, 334)) -
                                    luma(coloredOutput.at<cv::Vec4b>(150, 335));
    require(showThroughAfter >= 0.0 && showThroughAfter <= showThroughBefore * 2.0 + 2.0,
            "document color over-amplified faint back-page show-through");
    for (int x = 120; x <= 360; x += 30) {
        require(std::abs(luma(coloredOutput.at<cv::Vec4b>(255, x)) -
                         luma(coloredOutput.at<cv::Vec4b>(256, x))) <= 1.0,
                "document color added a strip seam");
    }
    // Old gray/bg*255 clips both levels here. Headroom must keep them distinct.
    cv::Mat dense(513, 1025, CV_8UC1, cv::Scalar(150));
    dense(cv::Rect(450, 230, 100, 50)).setTo(240);
    dense(cv::Rect(499, 230, 1, 50)).setTo(220);
    illuminationNormalize(dense, dense);
    require(dense.at<uchar>(250, 502) > dense.at<uchar>(250, 499), "highlight clipping erased pale stroke");
    std::cout << "PASS: shadows, thin/pale strokes, seams, tiny/odd/strided sizes, aliasing, black input.\n";
}

int main(int argc, char** argv) {
    cv::setNumThreads(1);
    regressions();
    if (argc > 1 && std::string(argv[1]) == "--benchmark") {
        const auto page = shadowPage(cv::Size(6120, 8160));
        for (auto mode : {EnhanceMode::kGrayscale, EnhanceMode::kMagicColor}) {
            const auto start = std::chrono::steady_clock::now();
            cv::Mat output;
            require(applyEnhance(page, output, mode), "large-page enhancement failed");
            const auto elapsed = std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now() - start).count();
            std::cout << "50MP mode " << static_cast<int>(mode) << ": " << elapsed << " ms, " << output.cols << 'x' << output.rows << '\n';
        }
    }
    return 0;
}
