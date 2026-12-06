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
 * Seam-safe offline enhancement.
 *
 * Every tile reads from an immutable source image and writes to a separate
 * destination image. This prevents already-processed neighboring tiles from
 * contaminating later tiles. A generous overlap reduces edge artifacts.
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
        Utils.bitmapToMat(bitmap, source)
        source.copyTo(output)

        val tileCore = 768
        val overlap = 96
        try {
            var y = 0
            while (y < source.rows()) {
                var x = 0
                val coreHeight = minOf(tileCore, source.rows() - y)
                while (x < source.cols()) {
                    val coreWidth = minOf(tileCore, source.cols() - x)
                    val left = maxOf(0, x - overlap)
                    val top = maxOf(0, y - overlap)
                    val right = minOf(source.cols(), x + coreWidth + overlap)
                    val bottom = minOf(source.rows(), y + coreHeight + overlap)
                    val patch = source.submat(Rect(left, top, right - left, bottom - top))
                    val rgb = Mat()
                    val denoised = Mat()
                    val blurred = Mat()
                    val sharpened = Mat()
                    val rgba = Mat()
                    try {
                        Imgproc.cvtColor(patch, rgb, Imgproc.COLOR_RGBA2RGB)
                        // Mild denoising; avoid aggressive smoothing of fine details.
                        Photo.fastNlMeansDenoisingColored(rgb, denoised, 2f, 2f, 7, 21)
                        Imgproc.GaussianBlur(denoised, blurred, org.opencv.core.Size(0.0, 0.0), 0.8)
                        Core.addWeighted(denoised, 1.08, blurred, -0.08, 0.0, sharpened)
                        Imgproc.cvtColor(sharpened, rgba, Imgproc.COLOR_RGB2RGBA)

                        val cropX = x - left
                        val cropY = y - top
                        val processedCore = rgba.submat(Rect(cropX, cropY, coreWidth, coreHeight))
                        val destination = output.submat(Rect(x, y, coreWidth, coreHeight))
                        try {
                            processedCore.copyTo(destination)
                        } finally {
                            processedCore.release()
                            destination.release()
                        }
                    } finally {
                        patch.release()
                        rgb.release()
                        denoised.release()
                        blurred.release()
                        sharpened.release()
                        rgba.release()
                    }
                    x += coreWidth
                }
                y += coreHeight
            }
            Utils.matToBitmap(output, bitmap)
            return true
        } catch (error: Throwable) {
            // Preserve the original image if native processing fails.
            return false
        } finally {
            source.release()
            output.release()
        }
    }
}
