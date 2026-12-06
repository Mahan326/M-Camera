package com.mahan.mcamera

import android.content.Context
import android.graphics.Bitmap
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.Rect
import org.opencv.imgproc.Imgproc

/**
 * Fast offline detail enhancement.
 *
 * The previous per-tile Non-Local Means denoiser was too computationally
 * expensive for high-resolution photos on mobile CPUs. This pipeline uses
 * bounded-memory Gaussian detail enhancement instead. It does not claim
 * neural super-resolution or multi-frame denoising.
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

            val tileCore = profile.tileCore.coerceIn(384, 768)
            val overlap = 16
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
                    val blurred = Mat()
                    val detail = Mat()
                    try {
                        Imgproc.GaussianBlur(
                            patch, blurred, org.opencv.core.Size(0.0, 0.0),
                            profile.sharpenRadius
                        )
                        Core.addWeighted(
                            patch, profile.detailAmount,
                            blurred, 1.0 - profile.detailAmount,
                            0.0, detail
                        )
                        val core = detail.submat(Rect(x - left, y - top, coreWidth, coreHeight))
                        val destination = output.submat(Rect(x, y, coreWidth, coreHeight))
                        try { core.copyTo(destination) } finally {
                            core.release()
                            destination.release()
                        }
                    } finally {
                        patch.release()
                        blurred.release()
                        detail.release()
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
