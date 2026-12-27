#include "enhance.h"
#include <opencv2/imgproc.hpp>
#include <iostream>
#include <vector>

// Reference matches the original full-frame ORIGINAL pipeline. Compare every pixel,
// including strip boundaries, on odd dimensions and a strided source ROI.
cv::Mat reference(const cv::Mat& input) {
    cv::Mat rgb, lab, blurred, output;
    cv::cvtColor(input, rgb, cv::COLOR_RGBA2RGB);
    cv::cvtColor(rgb, lab, cv::COLOR_RGB2Lab);
    std::vector<cv::Mat> channels;
    cv::split(lab, channels);
    cv::GaussianBlur(channels[0], blurred, cv::Size(0, 0), 1.2);
    cv::addWeighted(channels[0], 2.0, blurred, -1.0, 0, channels[0]);
    cv::merge(channels, lab);
    cv::cvtColor(lab, rgb, cv::COLOR_Lab2RGB);
    cv::cvtColor(rgb, output, cv::COLOR_RGB2RGBA);
    return output;
}

int main() {
    cv::setNumThreads(1);
    cv::RNG random(42);
    for (const auto size : {cv::Size(1, 1), cv::Size(1, 513), cv::Size(513, 1),
                           cv::Size(319, 257), cv::Size(1024, 1025), cv::Size(819, 777)}) {
        cv::Mat backing(size.height + 2, size.width + 6, CV_8UC4);
        random.fill(backing, cv::RNG::UNIFORM, 0, 256);
        cv::Mat input = backing(cv::Rect(3, 1, size.width, size.height));
        const cv::Mat original = input.clone();
        const cv::Mat expected = reference(original);
        cv::Mat actual;
        if (!applyEnhance(input, actual, EnhanceMode::kOriginal)) return 1;
        const double difference = cv::norm(expected, actual, cv::NORM_INF);
        if (difference != 0 || cv::norm(original, input, cv::NORM_INF) != 0) {
            std::cerr << size << " mismatch " << difference << '\n';
            return 1;
        }
    }
    std::cout << "Strip sharpening equals full-frame reference; source unchanged.\n";
}
