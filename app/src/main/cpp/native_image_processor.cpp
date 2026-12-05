#include <jni.h>
#include <android/bitmap.h>
#include <algorithm>
#include <cmath>
#include <cstdint>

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

    // Gentle contrast curve; preserve alpha and avoid aggressive sharpening artifacts.
    if (info.format == ANDROID_BITMAP_FORMAT_RGBA_8888) {
        auto* row = static_cast<uint8_t*>(pixels);
        for (uint32_t y = 0; y < info.height; ++y) {
            auto* px = reinterpret_cast<uint32_t*>(row + y * info.stride);
            for (uint32_t x = 0; x < info.width; ++x) {
                uint32_t p = px[x];
                const float a = static_cast<float>((p >> 24) & 0xFF);
                float r = static_cast<float>((p >> 16) & 0xFF);
                float g = static_cast<float>((p >> 8) & 0xFF);
                float b = static_cast<float>(p & 0xFF);
                constexpr float contrast = 1.035f;
                r = (r - 127.5f) * contrast + 127.5f;
                g = (g - 127.5f) * contrast + 127.5f;
                b = (b - 127.5f) * contrast + 127.5f;
                px[x] = (static_cast<uint32_t>(clampByte(a)) << 24) |
                        (static_cast<uint32_t>(clampByte(r)) << 16) |
                        (static_cast<uint32_t>(clampByte(g)) << 8) |
                        static_cast<uint32_t>(clampByte(b));
            }
        }
    } else {
        auto* row = static_cast<uint8_t*>(pixels);
        for (uint32_t y = 0; y < info.height; ++y) {
            auto* px = reinterpret_cast<uint16_t*>(row + y * info.stride);
            for (uint32_t x = 0; x < info.width; ++x) {
                uint16_t p = px[x];
                int r = (p >> 11) & 0x1F;
                int g = (p >> 5) & 0x3F;
                int b = p & 0x1F;
                r = std::max(0, std::min(31, static_cast<int>((r - 15.5f) * 1.035f + 15.5f)));
                g = std::max(0, std::min(63, static_cast<int>((g - 31.5f) * 1.035f + 31.5f)));
                b = std::max(0, std::min(31, static_cast<int>((b - 15.5f) * 1.035f + 15.5f)));
                px[x] = static_cast<uint16_t>((r << 11) | (g << 5) | b);
            }
        }
    }

    AndroidBitmap_unlockPixels(env, bitmap);
    return JNI_TRUE;
}
