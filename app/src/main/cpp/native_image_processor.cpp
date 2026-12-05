#include <jni.h>
#include <android/bitmap.h>
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <vector>

static inline uint8_t clampByte(float value) {
    return static_cast<uint8_t>(std::max(0.0f, std::min(255.0f, value)));
}

extern "C"
JNIEXPORT jboolean JNICALL
Java_com_mahan_mcamera_NativeImageProcessor_enhanceBitmap(
        JNIEnv* env, jobject /* thiz */, jobject bitmap) {
    if (bitmap == nullptr) return JNI_FALSE;

    AndroidBitmapInfo info{};
    if (AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS) {
        return JNI_FALSE;
    }
    if (info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 &&
        info.format != ANDROID_BITMAP_FORMAT_RGB_565) {
        return JNI_FALSE;
    }

    void* pixels = nullptr;
    if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS) {
        return JNI_FALSE;
    }

    if (info.format == ANDROID_BITMAP_FORMAT_RGBA_8888 && info.width > 2 && info.height > 2) {
        // Noise-aware luminance unsharp mask. A small threshold avoids sharpening tiny
        // pixel fluctuations; chroma is scaled with luminance to reduce color fringes.
        const size_t byteCount = static_cast<size_t>(info.stride) * info.height;
        std::vector<uint8_t> source(byteCount);
        std::memcpy(source.data(), pixels, byteCount);
        auto* output = static_cast<uint8_t*>(pixels);
        const auto luminance = [](const uint8_t* p) -> float {
            return 0.2126f * p[0] + 0.7152f * p[1] + 0.0722f * p[2];
        };

        for (uint32_t y = 1; y + 1 < info.height; ++y) {
            for (uint32_t x = 1; x + 1 < info.width; ++x) {
                const size_t i = static_cast<size_t>(y) * info.stride + x * 4;
                const auto* center = source.data() + i;
                const float centerY = luminance(center);
                const float topY = luminance(center - info.stride);
                const float bottomY = luminance(center + info.stride);
                const float leftY = luminance(center - 4);
                const float rightY = luminance(center + 4);
                const float tlY = luminance(center - info.stride - 4);
                const float trY = luminance(center - info.stride + 4);
                const float blY = luminance(center + info.stride - 4);
                const float brY = luminance(center + info.stride + 4);
                const float blurY = (4.0f * centerY + 2.0f * (topY + bottomY + leftY + rightY)
                                     + tlY + trY + blY + brY) / 16.0f;
                float detail = centerY - blurY;
                if (std::abs(detail) < 3.0f) detail = 0.0f;
                detail = std::max(-18.0f, std::min(18.0f, detail * 0.42f));
                const float adjustedY = std::max(0.0f, std::min(255.0f, centerY + detail));
                const float scale = centerY > 1.0f ? adjustedY / centerY : 1.0f;
                output[i] = clampByte(center[0] * scale);
                output[i + 1] = clampByte(center[1] * scale);
                output[i + 2] = clampByte(center[2] * scale);
                output[i + 3] = center[3];
            }
        }
    } else if (info.format == ANDROID_BITMAP_FORMAT_RGB_565) {
        auto* row = static_cast<uint8_t*>(pixels);
        for (uint32_t y = 0; y < info.height; ++y) {
            auto* px = reinterpret_cast<uint16_t*>(row + y * info.stride);
            for (uint32_t x = 0; x < info.width; ++x) {
                uint16_t p = px[x];
                int r = (p >> 11) & 0x1F;
                int g = (p >> 5) & 0x3F;
                int b = p & 0x1F;
                r = std::max(0, std::min(31, static_cast<int>((r - 15.5f) * 1.025f + 15.5f)));
                g = std::max(0, std::min(63, static_cast<int>((g - 31.5f) * 1.025f + 31.5f)));
                b = std::max(0, std::min(31, static_cast<int>((b - 15.5f) * 1.025f + 15.5f)));
                px[x] = static_cast<uint16_t>((r << 11) | (g << 5) | b);
            }
        }
    }

    AndroidBitmap_unlockPixels(env, bitmap);
    return JNI_TRUE;
}
