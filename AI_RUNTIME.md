# Offline AI model runtime

M-Camera 0.4.6 adds the ONNX Runtime Android library and a small Kotlin wrapper.

## Current scope

- Load an ONNX model from app-private storage or from `app/src/main/assets/models/`.
- Create float input tensors with explicit dimensions.
- Open an inference session and run it using ONNX Runtime's Java API.
- Keep the runtime independent from a particular image model.

This is an inference foundation, not an image-enhancement feature by itself. No neural model is bundled yet, and the camera pipeline does not call this runtime yet.

## Basic integration

```kotlin
val session = OnnxModelRuntime.openBundledSession(
    context = context,
    assetName = "your-model.onnx",
    intraOpThreads = 2
)

val input = OnnxModelRuntime.createFloatTensor(
    data = inputFloats,
    shape = longArrayOf(1, 3, inputHeight.toLong(), inputWidth.toLong())
)

try {
    session.run(mapOf(session.inputNames.first() to input)).use { result ->
        // Decode the output according to the selected model's documented layout.
    }
} finally {
    input.close()
    session.close()
}
```

The example tensor shape is only illustrative. A real model adapter must use the exact input names, dimensions, color order, normalization, tiling strategy, and output layout required by its model.

## Next steps

1. Select a permissively licensed image restoration model with a verified ONNX export.
2. Record its license, source, input/output tensor contract, and model size.
3. Add a small test image and a model-specific adapter.
4. Benchmark CPU inference and memory usage before enabling any accelerator.
5. Compare the same model with ncnn on representative low-, mid-, and high-tier Android devices.

The app should continue to work without a model installed; the current OpenCV/native path remains separate.
