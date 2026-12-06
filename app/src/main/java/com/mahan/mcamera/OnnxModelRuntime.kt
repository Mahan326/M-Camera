package com.mahan.mcamera

import android.content.Context
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.nio.FloatBuffer

/**
 * Local ONNX inference foundation.
 *
 * Models are loaded from app-private storage or bundled assets. No network
 * requests are made by this class. Model-specific image preprocessing and
 * output decoding must be implemented by the model adapter that calls it.
 */
object OnnxModelRuntime {
    @Volatile
    private var ortEnvironment: OrtEnvironment? = null

    internal fun environmentForAdapter(): OrtEnvironment = environment()

    private fun environment(): OrtEnvironment {
        ortEnvironment?.let { return it }
        return synchronized(this) {
            ortEnvironment ?: OrtEnvironment.getEnvironment().also {
                ortEnvironment = it
            }
        }
    }

    /**
     * Copies a bundled ONNX model to app-private storage for file-based loading.
     * The asset should live under app/src/main/assets/models/.
     */
    fun copyBundledModel(context: Context, assetName: String): File {
        require(assetName.isNotBlank()) { "Model asset name cannot be empty." }
        val modelDirectory = File(context.filesDir, "onnx-models")
        if (!modelDirectory.exists() && !modelDirectory.mkdirs()) {
            throw IllegalStateException("Could not create private model directory.")
        }

        val outputFile = File(modelDirectory, assetName.substringAfterLast('/'))
        if (!outputFile.exists() || outputFile.length() == 0L) {
            context.assets.open("models/$assetName").use { input ->
                outputFile.outputStream().use { output -> input.copyTo(output) }
            }
        }
        check(outputFile.isFile && outputFile.length() > 0L) {
            "The ONNX model file is missing or empty."
        }
        return outputFile
    }

    /**
     * Opens a local ONNX model. CPU execution is the portable baseline;
     * accelerator providers will be evaluated separately per device/model.
     */
    fun openSession(modelFile: File, intraOpThreads: Int = 2): OrtSession {
        require(modelFile.isFile && modelFile.length() > 0L) {
            "A valid local ONNX model file is required."
        }
        val options = OrtSession.SessionOptions()
        return try {
            options.setIntraOpNumThreads(intraOpThreads.coerceIn(1, 8))
            options.setInterOpNumThreads(1)
            environment().createSession(modelFile.absolutePath, options)
        } finally {
            options.close()
        }
    }

    /** Opens a model bundled in app/src/main/assets/models/. */
    fun openBundledSession(
        context: Context,
        assetName: String,
        intraOpThreads: Int = 2
    ): OrtSession = openSession(copyBundledModel(context, assetName), intraOpThreads)

    /**
     * Creates a float input tensor. The caller owns the returned tensor and
     * must close it after session.run() completes.
     */
    fun createFloatTensor(data: FloatArray, shape: LongArray): OnnxTensor {
        require(shape.isNotEmpty() && shape.all { it > 0L }) {
            "Tensor dimensions must be positive."
        }
        val expectedElements = shape.fold(1L) { total, dimension ->
            Math.multiplyExact(total, dimension)
        }
        require(expectedElements == data.size.toLong()) {
            "Tensor shape does not match the input data length."
        }
        return OnnxTensor.createTensor(environment(), FloatBuffer.wrap(data), shape)
    }
}
