#include "yuv_frame.h"

cv::Mat wrapYPlane(uint8_t* ptr, int width, int height, int rowStride) {
    return cv::Mat(height, width, CV_8UC1, ptr, rowStride);
}
