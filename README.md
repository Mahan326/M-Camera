# M-Camera

An independent Android camera app with a custom interface and a Kotlin + C++ architecture.

## Current foundation

- Kotlin + CameraX for camera preview, capture, and Android integration.
- C++ through JNI for native bitmap processing.
- A minimal dark interface with a distinct visual identity.
- Captured photos are saved to the Pictures/M-Camera gallery folder.
- Android NDK / CMake build configuration.

## Build

Open this repository in Android Studio with Android SDK 35, Android NDK, and CMake 3.22.1 installed. Let Gradle sync, then build the `app` debug variant.

## Important camera capability note

The available capture size and manual controls depend on the phone's camera hardware and vendor camera stack. This initial CameraX foundation does not promise native 32 MP capture on every device. Actual supported resolutions must be queried from the device and verified with test captures.

## Native processing

The first C++ routine applies a very mild contrast adjustment to a decoded bitmap. It is a proof of the Kotlin/JNI/C++ pipeline, not an AI enhancement or super-resolution model yet.
