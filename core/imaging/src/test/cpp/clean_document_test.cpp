// Host regression/benchmark: g++ -std=c++17 -O2 -I/usr/include/opencv5
// clean_document_test.cpp -lopencv_imgproc -lopencv_core -o clean_document_test
#include "../../main/cpp/enhance.cpp"
#include <chrono>
#include <iostream>
#include <stdexcept>
#include <string>

static void check(bool ok, const char* message) {
    if (!ok) throw std::runtime_error(message);
}

static cv::Mat fixture(cv::Size size) {
    cv::Mat page(size, CV_8UC4);
    for (int y = 0; y < page.rows; ++y) {
        auto* row = page.ptr<cv::Vec4b>(y);
        for (int x = 0; x < page.cols; ++x) {
            const int shade = 120 + 110 * x / std::max(1, page.cols - 1);
            const int noise = (x * 17 + y * 23) % 7 - 3;
            row[x] = cv::Vec4b(shade + noise, shade + noise + 7, shade + noise + 14, 203);
        }
    }
    return page;
}

static void regressions() {
    cv::Mat invalid, output;
    check(!applyEnhance(invalid, output, EnhanceMode::kCleanDocument), "empty input accepted");
    cv::Mat rgb(8, 8, CV_8UC3);
    check(!applyEnhance(rgb, output, EnhanceMode::kCleanDocument), "wrong pixel type accepted");
    for (auto size : {cv::Size(1, 1), cv::Size(1, 777), cv::Size(777, 1),
                      cv::Size(7, 9), cv::Size(319, 257), cv::Size(1025, 769)}) {
        cv::Mat backing(size.height + 2, size.width + 6, CV_8UC4);
        fixture(size).copyTo(backing(cv::Rect(3, 1, size.width, size.height)));
        const auto input = backing(cv::Rect(3, 1, size.width, size.height));
        const auto original = input.clone();
        check(applyEnhance(input, output, EnhanceMode::kCleanDocument), "strided input failed");
        check(output.size() == size && output.type() == CV_8UC4, "resolution changed");
        check(cv::norm(input, original, cv::NORM_INF) == 0, "input mutated");
        cv::Mat packedOutput;
        applyEnhance(original, packedOutput, EnhanceMode::kCleanDocument);
        check(cv::norm(output, packedOutput, cv::NORM_INF) == 0, "ROI read outside its source bounds");
        for (int y = 0; y < output.rows; ++y) for (int x = 0; x < output.cols; ++x)
            check(output.at<cv::Vec4b>(y, x)[3] == 203, "alpha changed");
    }
    auto page = fixture(cv::Size(1025, 777));
    for (int x : {100, 300, 700, 900}) for (int y = 64; y < 700; ++y) {
        auto& pixel = page.at<cv::Vec4b>(y, x);
        for (int c = 0; c < 3; ++c) pixel[c] -= x == 300 || x == 900 ? 10 : 65;
    }
    // Blue ink and neutral-gray table fills must survive channel correction.
    page(cv::Rect(430, 120, 40, 80)).setTo(cv::Scalar(150, 150, 150, 203));
    for (int y = 100; y < 650; ++y) page.at<cv::Vec4b>(y, 600) = cv::Vec4b(35, 75, 145, 203);
    for (int y = 240; y < 280; ++y) {
        auto& pixel = page.at<cv::Vec4b>(y, 150 + y - 240);
        for (int c = 0; c < 3; ++c) pixel[c] -= 10;
    }
    for (int x = 470; x < 520; ++x) {
        auto& pixel = page.at<cv::Vec4b>(460, x);
        for (int c = 0; c < 3; ++c) pixel[c] -= 10;
    }
    check(applyEnhance(page, output, EnhanceMode::kCleanDocument), "page failed");
    int white = 0, samples = 0;
    for (int y = 40; y < 740; y += 7) for (int x : {40, 200, 800, 980}) {
        const auto pixel = output.at<cv::Vec4b>(y, x);
        white += pixel[0] >= 250 && pixel[1] >= 250 && pixel[2] >= 250;
        ++samples;
    }
    check(white > samples * 0.9, "shaded tinted noisy paper not whitened");
    for (int x : {100, 300, 700, 900}) for (int y : {128, 255, 256, 257, 512}) {
        const int contrast = output.at<cv::Vec4b>(y, x + 2)[0] - output.at<cv::Vec4b>(y, x)[0];
        check(contrast >= (x == 300 || x == 900 ? 5 : 40), "thin/pale stroke lost");
    }
    check(output.at<cv::Vec4b>(200, 600)[2] > output.at<cv::Vec4b>(200, 600)[1] + 20,
          "blue ink hue lost");
    check(output.at<cv::Vec4b>(150, 450)[0] < 245, "gray table fill erased");
    for (int y = 245; y < 275; ++y) {
        const int x = 150 + y - 240;
        check(output.at<cv::Vec4b>(y, x + 3)[0] - output.at<cv::Vec4b>(y, x)[0] >= 5,
              "diagonal pencil stroke lost");
    }
    for (int x = 475; x < 515; ++x)
        check(output.at<cv::Vec4b>(457, x)[0] - output.at<cv::Vec4b>(460, x)[0] >= 5,
              "horizontal pale stroke lost");
    cv::Mat monotonic(128, 512, CV_8UC4, cv::Scalar(240, 240, 240, 255));
    for (int x = 0; x < 256; ++x) monotonic.at<cv::Vec4b>(64, x + 128) = cv::Vec4b(x, x, x, 255);
    check(applyEnhance(monotonic, output, EnhanceMode::kCleanDocument), "ramp failed");
    for (int x = 129; x < 384; ++x)
        check(output.at<cv::Vec4b>(64, x)[0] >= output.at<cv::Vec4b>(64, x - 1)[0], "tone reversal");
    check(output.at<cv::Vec4b>(64, 128)[0] == 0, "black ink lifted");
    check(output.at<cv::Vec4b>(64, 358)[0] < output.at<cv::Vec4b>(64, 368)[0], "pale ink clipped");
    // Real capture grain can be substantially stronger than the low-noise fixture.
    // Cleanup should compress it while preserving the image's sampling grid.
    cv::Mat noisy(257, 319, CV_8UC4);
    cv::RNG rng(815);
    for (int y = 0; y < noisy.rows; ++y) for (int x = 0; x < noisy.cols; ++x) {
        const int level = 225 + rng.uniform(-15, 16);
        noisy.at<cv::Vec4b>(y, x) = cv::Vec4b(level, level + 4, level + 8, 255);
    }
    applyEnhance(noisy, output, EnhanceMode::kCleanDocument);
    cv::Scalar beforeMean, beforeStd, afterMean, afterStd;
    cv::meanStdDev(noisy, beforeMean, beforeStd);
    cv::meanStdDev(output, afterMean, afterStd);
    check(afterMean[0] > 250 && afterStd[0] < beforeStd[0] * 0.7, "paper grain not suppressed");
    // v26 left strongly colored speckles in gray printed regions. Independent
    // channel noise must become neutral without erasing saturated thin pen ink.
    cv::Mat colorNoise(320, 480, CV_8UC4, cv::Scalar(230, 230, 230, 255));
    for (int y = 64; y < 256; ++y) for (int x = 64; x < 416; ++x) {
        if (y % 64 >= 32) continue;
        const int grain = rng.uniform(-8, 9);
        colorNoise.at<cv::Vec4b>(y, x) = cv::Vec4b(
            145 + grain + rng.uniform(-12, 13), 145 + grain + rng.uniform(-12, 13),
            145 + grain + rng.uniform(-12, 13), 255);
    }
    for (int y = 40; y < 280; ++y) {
        colorNoise.at<cv::Vec4b>(y, 55) = cv::Vec4b(35, 75, 145, 255);
        colorNoise.at<cv::Vec4b>(y, 425) = cv::Vec4b(180, 45, 35, 255);
    }
    colorNoise(cv::Rect(20, 10, 400, 18)).setTo(cv::Scalar(245, 225, 90, 255));
    applyEnhance(colorNoise, output, EnhanceMode::kCleanDocument);
    double spreadSum = 0;
    int count = 0;
    double graySum = 0;
    for (int y = 80; y < 240; ++y) for (int x = 80; x < 400; ++x) {
        if (y % 64 >= 28) continue;
        const auto& pixel = output.at<cv::Vec4b>(y, x);
        spreadSum += std::max({pixel[0], pixel[1], pixel[2]}) - std::min({pixel[0], pixel[1], pixel[2]});
        graySum += (pixel[0] + pixel[1] + pixel[2]) / 3.0;
        ++count;
    }
    check(spreadSum / count < 5.0, "colored grain survived in neutral printed region");
    check(graySum / count < 230.0, "cleanup erased neutral-gray table shading");
    check(output.at<cv::Vec4b>(150, 55)[2] > output.at<cv::Vec4b>(150, 55)[1] + 20,
          "chroma cleanup erased thin blue pen");
    check(output.at<cv::Vec4b>(150, 425)[0] > output.at<cv::Vec4b>(150, 425)[1] + 20,
          "chroma cleanup erased thin red pen");
    check(output.at<cv::Vec4b>(18, 200)[1] > output.at<cv::Vec4b>(18, 200)[2] + 40,
          "chroma cleanup erased yellow highlighter");
    // Halo boundaries must equal a single whole-image neighborhood operation.
    cv::Mat fullGray, fullFiltered, fullSums, fullDx, fullDy, fullEdges;
    cv::cvtColor(colorNoise, fullGray, cv::COLOR_RGBA2GRAY);
    cv::bilateralFilter(fullGray, fullFiltered, 7, 35.0, 3.0, cv::BORDER_REPLICATE);
    const auto edgeSupport = [](const cv::Mat& gray, cv::Mat& dx, cv::Mat& dy, cv::Mat& edges) {
        cv::Sobel(gray, dx, CV_16S, 1, 0, 3, 1, 0, cv::BORDER_REPLICATE);
        cv::Sobel(gray, dy, CV_16S, 0, 1, 3, 1, 0, cv::BORDER_REPLICATE);
        cv::convertScaleAbs(dx, dx);
        cv::convertScaleAbs(dy, dy);
        cv::max(dx, dy, edges);
        cv::dilate(edges, edges, cv::getStructuringElement(cv::MORPH_RECT, cv::Size(3, 3)),
                   cv::Point(-1, -1), 1, cv::BORDER_REPLICATE);
    };
    edgeSupport(fullGray, fullDx, fullDy, fullEdges);
    cv::boxFilter(colorNoise, fullSums, CV_32S, cv::Size(17, 17), cv::Point(-1, -1),
                  false, cv::BORDER_REPLICATE | cv::BORDER_ISOLATED);
    for (int begin = 0; begin < colorNoise.rows; begin += 64) {
        const int end = std::min(begin + 64, colorNoise.rows);
        const int haloBegin = std::max(0, begin - 8), haloEnd = std::min(colorNoise.rows, end + 8);
        cv::Mat localGray, localFiltered, localSums, localDx, localDy, localEdges;
        cv::cvtColor(colorNoise.rowRange(haloBegin, haloEnd), localGray, cv::COLOR_RGBA2GRAY);
        cv::bilateralFilter(localGray, localFiltered, 7, 35.0, 3.0, cv::BORDER_REPLICATE);
        edgeSupport(localGray, localDx, localDy, localEdges);
        cv::boxFilter(colorNoise.rowRange(haloBegin, haloEnd), localSums, CV_32S,
                      cv::Size(17, 17), cv::Point(-1, -1), false, cv::BORDER_REPLICATE | cv::BORDER_ISOLATED);
        check(cv::norm(fullFiltered.rowRange(begin, end),
                       localFiltered.rowRange(begin - haloBegin, end - haloBegin), cv::NORM_INF) == 0,
              "luma cleanup created strip seams");
        check(cv::norm(fullSums.rowRange(begin, end),
                       localSums.rowRange(begin - haloBegin, end - haloBegin), cv::NORM_INF) == 0,
              "chroma cleanup created strip seams");
        check(cv::norm(fullEdges.rowRange(begin, end),
                       localEdges.rowRange(begin - haloBegin, end - haloBegin), cv::NORM_INF) == 0,
              "edge protection created strip seams");
    }
    // Row scheduling must not affect output, including across old strip boundaries.
    cv::Mat one, many;
    cv::setNumThreads(1);
    applyEnhance(page, one, EnhanceMode::kCleanDocument);
    cv::setNumThreads(4);
    applyEnhance(page, many, EnhanceMode::kCleanDocument);
    check(cv::norm(one, many, cv::NORM_INF) == 0, "parallel seams/non-determinism");
    // Hard text edges and isolated tiny dark marks must keep their sampling grid.
    cv::Mat glyphs(257, 319, CV_8UC4, cv::Scalar(240, 240, 240, 255));
    for (int y = 40; y < 220; ++y) {
        glyphs.at<cv::Vec4b>(y, 80) = cv::Vec4b(0, 0, 0, 255);
        glyphs.at<cv::Vec4b>(y, 100 + (y - 40) / 2) = cv::Vec4b(0, 0, 0, 255);
    }
    glyphs.at<cv::Vec4b>(65, 42) = cv::Vec4b(0, 0, 0, 255);
    applyEnhance(glyphs, output, EnhanceMode::kCleanDocument);
    for (int y = 0; y < glyphs.rows; ++y) for (int x = 0; x < glyphs.cols; ++x)
        check((glyphs.at<cv::Vec4b>(y, x)[0] == 0) == (output.at<cv::Vec4b>(y, x)[0] < 128),
              "noise cleanup changed narrow black glyph geometry");
    // A narrow antialiased stroke must keep its three-pixel dark core and
    // lighter shoulders, including where it crosses strip boundaries.
    cv::Mat antialias(257, 319, CV_8UC4, cv::Scalar(240, 240, 240, 255));
    for (int y = 20; y < 230; ++y) {
        antialias.at<cv::Vec4b>(y, 75) = cv::Vec4b(60, 60, 60, 255);
        for (int x : {74, 76}) antialias.at<cv::Vec4b>(y, x) = cv::Vec4b(140, 140, 140, 255);
        for (int x : {73, 77}) antialias.at<cv::Vec4b>(y, x) = cv::Vec4b(220, 220, 220, 255);
    }
    applyEnhance(antialias, output, EnhanceMode::kCleanDocument);
    for (int y : {30, 63, 64, 65, 127, 128, 129, 200}) {
        for (int x : {74, 75, 76})
            check(output.at<cv::Vec4b>(y, x)[0] < 128, "antialiased stroke narrowed");
        for (int x : {73, 77})
            check(output.at<cv::Vec4b>(y, x)[0] > 220, "antialiased stroke broadened");
    }
    // Moderate printed ink should reach a deeper black without becoming binary.
    cv::Mat contrastPage(160, 160, CV_8UC4, cv::Scalar(240, 240, 240, 255));
    cv::line(contrastPage, cv::Point(20, 20), cv::Point(20, 140), cv::Scalar(120, 120, 120, 255));
    applyEnhance(contrastPage, output, EnhanceMode::kCleanDocument);
    check(output.at<cv::Vec4b>(80, 20)[0] < 40 && output.at<cv::Vec4b>(80, 20)[0] > 5,
          "moderate printed ink not darkened continuously");
    // A short pencil mark cannot satisfy the longer paper/ink support check.
    // Keep its supported center visible instead of whitening the entire mark.
    cv::Mat shortPencil(129, 129, CV_8UC4, cv::Scalar(240, 240, 240, 255));
    cv::line(shortPencil, cv::Point(15, 15), cv::Point(19, 15), cv::Scalar(228, 228, 228, 255));
    applyEnhance(shortPencil, output, EnhanceMode::kCleanDocument);
    check(output.at<cv::Vec4b>(15, 17)[0] <= 250, "short supported pencil mark erased");
    check(output.at<cv::Vec4b>(20, 17)[0] == 255, "unprinted paper not white");
    std::cout << "PASS: deeper continuous printed ink; short/pale/colored marks; grain cleanup; highlights; glyph geometry; gray fills; tone ramps; ROI/alpha; strip halos; deterministic workers.\n";
}

int main(int argc, char** argv) {
    cv::setNumThreads(1);
    regressions();
    if (argc > 1 && std::string(argv[1]) == "--benchmark") {
        const auto page = fixture(cv::Size(6120, 8160));
        for (int threads : {1, 4}) {
            cv::setNumThreads(threads);
            for (auto mode : {EnhanceMode::kMagicColor, EnhanceMode::kCleanDocument}) {
                const auto start = std::chrono::steady_clock::now();
        cv::Mat output;
                check(applyEnhance(page, output, mode), "50MP failed");
                const auto ms = std::chrono::duration_cast<std::chrono::milliseconds>(
                    std::chrono::steady_clock::now() - start).count();
                std::cout << "50MP mode " << static_cast<int>(mode) << ", threads " << threads
                          << ": " << ms << " ms; " << output.cols << 'x' << output.rows << '\n';
            }
        }
    }
}
