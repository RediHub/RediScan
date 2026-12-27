# RediScan

RediScan is an Android document scanning app built with Kotlin, Jetpack Compose, Camera2, and native C++/OpenCV image processing.

## License

This source code is made available under the [PolyForm Shield License 1.0.0](LICENSE.md). You may view, build, modify, and use it for personal and work purposes, but you may not use it to provide a competing document scanning app or service.

The proprietary trained neural network models shipped in official RediScan releases are not included in this repository and are not covered by PolyForm Shield 1.0.0. See [NOTICE.md](NOTICE.md).

## Official Releases

Signed APKs containing the trained neural document-detection models are published at:

https://github.com/RediHub/rediscan-releases

## Building from Source

Requirements:
- Android SDK (API 37)
- Android NDK `27.0.12077973` and CMake `3.22.1`
- JDK 17

1. Download and trim the OpenCV 5 Android SDK into `third_party/opencv-android-sdk/` by following [third_party/README.md](third_party/README.md).
2. Build a debug APK:

```bash
./gradlew :app:assembleStandardDebug
```

Note on document detection: because the proprietary trained neural models are excluded from this repository, source builds run with neural detection disabled and fall back to manual crop adjustment during review. OpenCV is still used for native image processing, perspective warp, enhancement, sharpness scoring, and frame fusion.
