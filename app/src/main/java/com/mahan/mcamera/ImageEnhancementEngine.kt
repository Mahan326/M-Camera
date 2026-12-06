package com.mahan.mcamera

import android.graphics.Bitmap
import org.opencv.android.OpenCVLoader
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.Rect
import org.opencv.imgproc.CLAHE
import org.opencv.imgproc.Imgproc
import org.opencv.photo.Photo
import org.opencv.android.Utils

/**
 * Offline CPU image pipeline.
 * Processes overlapping tiles to keep peak memory bounded on 4 GB devices.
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
        val full = Mat()
        Utils.bitmapToMat(bitmap, full)
        val tileCore = 1024
        val overlap = 32
        try {
            var y = 0
            while (y < full.rows()) {
                var x = 0
                val coreHeight = minOf(tileCore, full.rows() - y)
                while (x < full.cols()) {
                    val coreWidth = minOf(tileCore, full.cols() - x)
                    val left = maxOf(0, x - overlap)
                    val top = maxOf(0, y - overlap)
                    val right = minOf(full.cols(), x + coreWidth + overlap)
                    val bottom = minOf(full.rows(), y + coreHeight + overlap)
                    val patch = full.submat(Rect(left, top, right - left, bottom - top))
                    val rgb = Mat()
                    val denoised = Mat()
                    val lab = Mat()
                    val channels = ArrayList<Mat>(3)
                    val enhanced = Mat()
                    val blurred = Mat()
                    val sharpened = Mat()
                    try {
                        Imgproc.cvtColor(patch, rgb, Imgproc.COLOR_RGBA2RGB)
                        // Conservative colored denoising to preserve fine edges and texture.
                        Photo.fastNlMeansDenoisingColored(rgb, denoised, 3f, 3f, 7, 13)
                        Imgproc.cvtColor(denoised, lab, Imgproc.COLOR_RGB2Lab)
                        Core.split(lab, channels)
                        val clahe: CLAHE = Imgproc.createCLAHE(1.35, org.opencv.core.Size(8.0, 8.0))
                        val equalized = Mat()
                        try {
                            clahe.apply(channels[0], equalized)
                            equalized.copyTo(channels[0])
                        } finally {
                            equalized.release()
                            clahe.collectGarbage()
                        }
                        Core.merge(channels, lab)
                        Imgproc.cvtColor(lab, enhanced, Imgproc.COLOR_Lab2RGB)
                        Imgproc.GaussianBlur(enhanced, blurred, org.opencv.core.Size(0.0, 0.0), 1.0)
                        Core.addWeighted(enhanced, 1.16, blurred, -0.16, 0.0, sharpened)
                        val cropX = x - left
                        val cropY = y - top
                        val processedCore = sharpened.submat(Rect(cropX, cropY, coreWidth, coreHeight))
                        val destination = full.submat(Rect(x, y, coreWidth, coreHeight))
                        try {
                            Imgproc.cvtColor(processedCore, destination, Imgproc.COLOR_RGB2RGBA)
                        } finally {
                            processedCore.release()
                            destination.release()
                        }
                    } finally {
                        patch.release()
                        rgb.release()
                        denoised.release()
                        lab.release()
                        for (channel in channels) channel.release()
                        enhanced.release()
                        blurred.release()
                        sharpened.release()
                    }
                    x += coreWidth
                }
                y += coreHeight
            }
            Utils.matToBitmap(full, bitmap)
            return true
        } finally {
            full.release()
        }
    }
}
