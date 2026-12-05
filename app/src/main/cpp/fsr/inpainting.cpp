#include <jni.h>
#include <complex>
#include <opencv2/core.hpp>
#include <opencv2/core/check.hpp>
#include <opencv2/imgproc.hpp>

// The Android OpenCV distribution provides core and imgproc but omits xphoto.
namespace cv::xphoto {
enum { INPAINT_FSR_BEST = 1, INPAINT_FSR_FAST = 2 };
}
#include "inpainting_fsr.impl.hpp"

extern "C" JNIEXPORT void JNICALL
Java_com_manga_translate_rendering_FsrFast_repair(JNIEnv *env, jobject, jlong rgbAddress,
                                                  jlong maskAddress, jlong samplesAddress,
                                                  jlong outputAddress) {
    try {
        const auto &rgb = *reinterpret_cast<cv::Mat *>(rgbAddress);
        const auto &holes = *reinterpret_cast<cv::Mat *>(maskAddress);
        const auto &samples = *reinterpret_cast<cv::Mat *>(samplesAddress);
        auto &output = *reinterpret_cast<cv::Mat *>(outputAddress);
        rgb.copyTo(output);
        if (cv::countNonZero(holes) == 0) return;

        cv::Mat invalid, image, restored;
        cv::bitwise_not(samples, invalid);
        std::vector<cv::Mat> channels;
        cv::split(rgb, channels);
        const bool gray = cv::norm(channels[0], channels[1], cv::NORM_INF, samples) == 0 &&
                          cv::norm(channels[0], channels[2], cv::NORM_INF, samples) == 0;
        if (gray) image = channels[0];
        else cv::cvtColor(rgb, image, cv::COLOR_RGB2BGR);
        image.setTo(cv::Scalar::all(0), invalid);
        cv::xphoto::inpaint_fsr(image, samples, restored, cv::xphoto::INPAINT_FSR_FAST);
        cv::Mat repairedRgb;
        cv::cvtColor(restored, repairedRgb, gray ? cv::COLOR_GRAY2RGB : cv::COLOR_BGR2RGB);
        repairedRgb.copyTo(output, holes);
    } catch (const std::exception &error) {
        env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), error.what());
    }
}
