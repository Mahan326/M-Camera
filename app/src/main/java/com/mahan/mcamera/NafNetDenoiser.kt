package com.mahan.mcamera

import android.graphics.Bitmap
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtSession
import java.io.File
import java.nio.FloatBuffer
import kotlin.math.max
import kotlin.math.min

/**
 * NAFNet SIDD width-32 inference adapter.
 *
 * Model contract: RGB float32 NCHW [1,3,768,768], range [0,1].
 * Tiling follows the upstream demo: 768px tiles, 64px overlap, mirror padding,
 * and only the central non-overlap region is copied to the output.
 */
object NafNetDenoiser {
    const val TILE_SIZE = 768
    const val OVERLAP = 64
    private const val STEP = TILE_SIZE - 2 * OVERLAP

    fun isModelInstalled(context: android.content.Context): Boolean =
        NafNetModelInstaller.installedModel(context) != null

    fun denoise(bitmap: Bitmap, modelFile: File, threads: Int = 2) {
        require(!bitmap.isRecycled) { "Input bitmap is recycled." }
        require(modelFile.isFile && modelFile.length() > 1_000_000L) {
            "NAFNet model is not installed."
        }

        val options = OrtSession.SessionOptions()
        val session = try {
            options.setIntraOpNumThreads(threads.coerceIn(1, 4))
            options.setInterOpNumThreads(1)
            OnnxModelRuntime.environmentForAdapter().createSession(modelFile.absolutePath, options)
        } finally {
            options.close()
        }

        try {
            val inputName = session.inputNames.firstOrNull()
                ?: throw IllegalStateException("NAFNet model has no input.")
            val outputName = session.outputNames.firstOrNull()
                ?: throw IllegalStateException("NAFNet model has no output.")
            val inputInfo = session.inputInfo[inputName]?.info as? ai.onnxruntime.TensorInfo
                ?: throw IllegalStateException("NAFNet input is not a tensor.")
            val expected = inputInfo.shape
            require(expected.size == 4 && expected[0] == 1L &&
                expected[1] == 3L && expected[2] == TILE_SIZE.toLong() &&
                expected[3] == TILE_SIZE.toLong()) {
                "Unexpected NAFNet input shape: ${expected.contentToString()}"
            }

            val width = bitmap.width
            val height = bitmap.height
            val tileCountX = (width + STEP - 1) / STEP
            val tileCountY = (height + STEP - 1) / STEP
            val outputPixels = IntArray(TILE_SIZE * TILE_SIZE)
            val rowPixels = IntArray(width)
            val tensorData = FloatArray(3 * TILE_SIZE * TILE_SIZE)
            val output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)

            try {
                for (tileY in 0 until tileCountY) {
                    val originY = tileY * STEP
                    val coreHeight = min(STEP, height - originY)
                    for (tileX in 0 until tileCountX) {
                        val originX = tileX * STEP
                        val coreWidth = min(STEP, width - originX)

                        // Fill one RGB planar NCHW tile. Reflection avoids black
                        // borders and matches the upstream reference implementation.
                        for (ty in 0 until TILE_SIZE) {
                            val sourceY = reflect(originY + ty - OVERLAP, height)
                            bitmap.getPixels(rowPixels, 0, width, 0, sourceY, width, 1)
                            val rowBase = ty * TILE_SIZE
                            for (tx in 0 until TILE_SIZE) {
                                val sourceX = reflect(originX + tx - OVERLAP, width)
                                val pixel = rowPixels[sourceX]
                                val index = rowBase + tx
                                tensorData[index] = ((pixel shr 16) and 0xff) / 255f
                                tensorData[TILE_SIZE * TILE_SIZE + index] =
                                    ((pixel shr 8) and 0xff) / 255f
                                tensorData[2 * TILE_SIZE * TILE_SIZE + index] =
                                    (pixel and 0xff) / 255f
                            }
                        }

                        val inputTensor = OnnxModelRuntime.createFloatTensor(
                            tensorData, longArrayOf(1, 3, TILE_SIZE.toLong(), TILE_SIZE.toLong())
                        )
                        try {
                            session.run(mapOf(inputName to inputTensor)).use { result ->
                                val outputTensor = result.get(outputName) as? OnnxTensor
                                    ?: throw IllegalStateException("NAFNet output is not a tensor.")
                                val values = outputTensor.floatBuffer
                                    ?: throw IllegalStateException("NAFNet output is not float data.")
                                val plane = TILE_SIZE * TILE_SIZE
                                require(values.remaining() == plane * 3) {
                                    "Unexpected NAFNet output tensor size."
                                }

                                // Copy only the central tile area, trimming overlap.
                                for (cy in 0 until coreHeight) {
                                    for (cx in 0 until coreWidth) {
                                        val sourceIndex = (cy + OVERLAP) * TILE_SIZE + cx + OVERLAP
                                        val red = toByte(values.get(sourceIndex))
                                        val green = toByte(values.get(plane + sourceIndex))
                                        val blue = toByte(values.get(2 * plane + sourceIndex))
                                        outputPixels[cy * coreWidth + cx] =
                                            (0xff shl 24) or (red shl 16) or (green shl 8) or blue
                                    }
                                }
                            }
                        } finally {
                            inputTensor.close()
                        }

                        // Write each core row directly; no full-resolution float tensor is allocated.
                        for (cy in 0 until coreHeight) {
                            output.setPixels(
                                outputPixels, cy * coreWidth, coreWidth,
                                originX, originY + cy, coreWidth, 1
                            )
                        }
                    }
                }

                val canvas = android.graphics.Canvas(bitmap)
                canvas.drawBitmap(output, 0f, 0f, null)
            } finally {
                output.recycle()
            }
        } finally {
            session.close()
        }
    }

    private fun reflect(position: Int, length: Int): Int {
        if (length <= 1) return 0
        val period = 2 * length - 2
        val folded = ((position % period) + period) % period
        return if (folded < length) folded else period - folded
    }

    private fun toByte(value: Float): Int =
        (value.coerceIn(0f, 1f) * 255f + 0.5f).toInt().coerceIn(0, 255)
}
