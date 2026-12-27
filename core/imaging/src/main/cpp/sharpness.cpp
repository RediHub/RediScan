#include "sharpness.h"

#include <opencv2/imgproc.hpp>  // Laplacian, fillConvexPoly

double computeQuadVol(const cv::Mat& gray, const cv::Point2f corners[4]) {
    cv::Mat mask = cv::Mat::zeros(gray.size(), CV_8UC1);
    cv::Point pts[4];
    for (int i = 0; i < 4; ++i) {
        pts[i] = cv::Point(cv::saturate_cast<int>(corners[i].x),
                            cv::saturate_cast<int>(corners[i].y));
    }
    cv::fillConvexPoly(mask, pts, 4, cv::Scalar(255));

    // Laplacian over the whole frame (default ksize=1, the standard
    // Pech-Pacheco VoL kernel) — cheap next to the Canny/contour work
    // quad_detect.cpp already does per frame; masking restricts the stats,
    // not the convolution.
    cv::Mat laplacian;
    cv::Laplacian(gray, laplacian, CV_64F);

    cv::Scalar mean, stddev;
    cv::meanStdDev(laplacian, mean, stddev, mask);
    return stddev[0] * stddev[0];  // variance = stddev^2
}
