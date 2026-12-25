#include "../../main/cpp/main_rear_crop.h"
#include <cassert>
#include <limits>

int main() {
    using namespace main_rear_crop;
    Registry registry;
    assert(registry.current().full());
    Crop focus{.25f,.5f,.5f,.5f};
    assert(registry.set(focus));
    for(Crop invalid: {Crop{-1,0,1,1},Crop{0,0,0,1},Crop{0,0,1,2},
            Crop{0,0,std::numeric_limits<float>::quiet_NaN(),1}}) {
        assert(!registry.set(invalid));assert(registry.current().left==.25f);
    }
    for(int video:{0,1,2,3,16,17,18})for(int sink=0;sink<34;sink++)for(bool ipk:{false,true})
        assert(applies(video,sink,ipk)==(video==17&&sink==32&&!ipk));
    for(int height:{240,480}) {
        // Padded stride and asymmetric pixels expose cropping, mirroring and source mutation errors.
        cv::Mat backing(height,736,CV_8UC4);cv::randu(backing,0,256);
        cv::Mat input=backing(cv::Rect(0,0,720,height)),original=input.clone(),scratch,expected;
        assert(render(input,Crop{},scratch).data==input.data);
        cv::resize(input(cv::Rect(180,height/2,360,height/2)),expected,input.size(),0,0,cv::INTER_LINEAR);
        cv::Mat actual=render(input,focus,scratch);
        assert(actual.size()==input.size());
        assert(cv::norm(actual,expected,cv::NORM_INF)==0);
        cv::flip(actual,actual,1);cv::flip(expected,expected,1);
        assert(cv::norm(actual,expected,cv::NORM_INF)==0);
        assert(cv::norm(input,original,cv::NORM_INF)==0);
        assert(registry.set(Crop{}));assert(registry.current().full());
    }
}
