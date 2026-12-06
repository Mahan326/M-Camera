package com.mahan.mcamera

import android.content.Context
import android.graphics.Bitmap
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.Rect
import org.opencv.imgproc.Imgproc
import org.opencv.photo.Photo

/**
 * Offline enhancement pipeline. Processing parameters are selected at runtime
 * from the device's memory class, low-RAM flag and currently available memory.
 */
object ImageEnhancementEngine {
    @Volatile private var initialized = false

    @Synchronized
    private fun ensureOpenCv(): Boolean {
        if (initialized) return true
        initialized = try { OpenCVLoader.initLocal() } catch (_: Throwable) { false }
        return initialized
    }

    fun process(bitmap: Bitmap, context: Context): Boolean {
        val profile = DevicePerformanceProfile.detect(context)
        if (!ensureOpenCv()) return NativeImageProcessor.enhanceBitmap(bitmap)
        val source = Mat()
        val output = Mat()
        try {
            Utils.bitmapToMat(bitmap, source)
            source.copyTo(output)
            val tileCore = profile.tileCore
            val overlap = profile.overlap
            var y = 0
            while (y < source.rows()) {
                val coreHeight = minOf(tileCore, source.rows() - y)
                var x = 0
                while (x < source.cols()) {
                    val coreWidth = minOf(tileCore, source.cols() - x)
                    val left = maxOf(0, x - overlap)
                    val top = maxOf(0, y - overlap)
                    val right = minOf(source.cols(), x + coreWidth + overlap)
                    val bottom = minOf(source.rows(), y + coreHeight + overlap)
                    val patch = source.submat(Rect(left, top, right - left, bottom - top))
                    val rgb = Mat()
                    val denoised = Mat()
                    val smooth = Mat()
                    val detail = Mat()
                    val rgba = Mat()
                    try {
                        Imgproc.cvtColor(patch, rgb, Imgproc.COLOR_RGBA2RGB)
                        Photo.fastNlMeansDenoisingColored(
                            rgb, denoised,
                            profile.lumaDenoise, profile.chromaDenoise, 7, 21
                        )
                        Imgproc.GaussianBlur(
                            denoised, smooth, org.opencv.core.Size(0.0, 0.0),
                            profile.sharpenRadius
                        )
                        Core.addWeighted(
                            denoised, profile.detailAmount,
                            smooth, 1.0 - profile.detailAmount,
                            0.0, detail
                        )
                        Imgproc.cvtColor(detail, rgba, Imgproc.COLOR_RGB2RGBA)
                        val core = rgba.submat(Rect(x - left, y - top, coreWidth, coreHeight))
                        val destination = output.submat(Rect(x, y, coreWidth, coreHeight))
                        try { core.copyTo(destination) } finally {
                            core.release()
                            destination.release()
                        }
                    } finally {
                        patch.release()
                        rgb.release()
                        denoised.release()
                        smooth.release()
                        detail.release()
                        rgba.release()
                    }
                    x += coreWidth
                }
                y += coreHeight
            }
            Utils.matToBitmap(output, bitmap)
            return true
        } catch (_: Throwable) {
            return false
        } finally {
            source.release()
            output.release()
        }
    }
}
