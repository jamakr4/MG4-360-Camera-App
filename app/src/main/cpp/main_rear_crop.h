#pragma once
#include <opencv2/core.hpp>
#include <opencv2/imgproc.hpp>
#include <cmath>
#include <mutex>
#include <stdexcept>

namespace main_rear_crop {
struct Crop {
    float left=0, top=0, width=1, height=1;
    bool full() const { return left==0 && top==0 && width==1 && height==1; }
    bool valid() const {
        return std::isfinite(left) && std::isfinite(top) && std::isfinite(width) && std::isfinite(height)
            && left>=0 && top>=0 && width>0 && height>0 && left+width<=1 && top+height<=1;
    }
};
class Registry {
    std::mutex mutex_;
    Crop crop_;
public:
    bool set(Crop crop) {
        if (!crop.valid()) return false;
        std::lock_guard<std::mutex> lock(mutex_); crop_=crop; return true;
    }
    Crop current() { std::lock_guard<std::mutex> lock(mutex_); return crop_; }
};
// Only this consumer is the Activity's rear output. Never crop other sinks or shared capture.
inline bool applies(int video, int sink, bool ipkRearview) { return video==17 && sink==32 && !ipkRearview; }
inline cv::Mat render(const cv::Mat& input, Crop crop, cv::Mat& scratch) {
    if (!crop.valid()) throw std::invalid_argument("Invalid main rear crop");
    if (crop.full() || input.empty()) return input;
    int x=static_cast<int>(crop.left*input.cols), y=static_cast<int>(crop.top*input.rows);
    int right=static_cast<int>((crop.left+crop.width)*input.cols);
    int bottom=static_cast<int>((crop.top+crop.height)*input.rows);
    if (right<=x || bottom<=y) return input;
    cv::resize(input(cv::Rect(x,y,right-x,bottom-y)),scratch,input.size(),0,0,cv::INTER_LINEAR);
    return scratch;
}
}
