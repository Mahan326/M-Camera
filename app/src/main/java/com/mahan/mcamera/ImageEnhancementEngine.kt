package com.mahan.mcamera

import android.graphics.Bitmap
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.Rect
import org.opencv.imgproc.Imgproc
import org.opencv.photo.Photo

/**
 * Offline photographic enhancement pipeline.
 * Tiles are read from the immutable source with enough overlap for the
 * denoiser's search window; only each tile's central region is copied out.
 */
object ImageEnhancementEngine {
    @Volatile private var initialized = false

    @Synchronized
    private fun ensureOpenCv(): Boolean {
        if (initialized) return true
        initialized = try { OpenCVLoader.initLocal() } catch (_: Throwable) { false }
        return initialized
    }

    fun process(bitmap: Bitmap): Boolean {
        if (!ensureOpenCv()) return NativeImageProcessor.enhanceBitmap(bitmap)
        val source = Mat()
        val output = Mat()
        try {
            Utils.bitmapToMat(bitmap, source)
            source.copyTo(output)
            val tileCore = 640
            val overlap = 112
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
                        // Stronger chroma/luma denoising for low-light JPEGs.
                        Photo.fastNlMeansDenoisingColored(rgb, denoised, 4.5f, 4.0f, 7, 21)
                        // Multi-scale restrained detail recovery; avoids aggressive halos.
                        Imgproc.GaussianBlur(denoised, smooth, org.opencv.core.Size(0.0, 0.0), 1.15)
                        Core.addWeighted(denoised, 1.18, smooth, -0.18, 0.0, detail)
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
