# Offline AI model runtime

M-Camera 0.4.7 adds a verified NAFNet SIDD model installer and a tiled ONNX inference adapter.

## Model source and integrity

- Model: NAFNet SIDD width-32, trained for smartphone image denoising.
- Package: `denoise-nafnet.dtmodel` from the darktable-ai `nightly-5.7.0` release.
- Package size: 108,413,592 bytes.
- SHA-256: `a21b7ae98a71d0faa7b033414f242fe4fcff1c831ddc2bc7d5624ba10ebc17a6`.
- The package is downloaded only after the user selects the model download item in Camera settings.
- The archive is checked by exact size and SHA-256 before extraction; installation uses a staging directory and only activates after both `model.onnx` and `config.json` are present.
- The model is stored in app-private storage. Network access is needed only for initial download; inference itself is offline.

## ONNX contract

- Input name: `input`; float32 NCHW `[1, 3, 768, 768]`.
- Output name: `output`; float32 NCHW `[1, 3, 768, 768]`.
- RGB values normalized to [0, 1].
- Static tile size: 768; overlap: 64; only the central tile region is stitched into the output.
- Edge padding uses reflection, matching the upstream model demo.

## Runtime behavior

- ONNX Runtime Android is used with CPU as the portable baseline.
- The camera flow uses NAFNet only when the model is installed and the captured image is at most 12 MP, limiting peak memory use. Larger captures retain the standard processing path.
- The original JPEG is saved separately before enhancement.
- NNAPI is not enabled by default because ONNX Runtime documents provider performance as model- and device-specific; CPU remains the compatibility baseline.

## Important validation status

This is an experimental first integration. A successful Android build verifies compilation, not visual quality or runtime compatibility on every phone. The model still needs on-device comparison using real camera photos, especially on low-memory devices. No super-resolution is claimed: this model performs denoising only.
