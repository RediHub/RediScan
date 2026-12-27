# RediScan

A fast, offline Android document scanner with no ads, no watermarks, no subscriptions, and no account required.

Built because most scanner apps either lock basic features behind a monthly plan, slap watermarks on PDFs, compress your scans, or require an account just to save a page.

## Download

Grab the latest signed APK from [**Releases**](https://github.com/RediHub/RediScan/releases/latest) or install via F-Droid.

- **Android:** 8.0+ (`arm64-v8a`)
- **F-Droid / Droid-ify / Neo Store:** Add the official repository at [**fdroid.redisense.com**](https://fdroid.redisense.com) (QR code & one-tap link) or paste:
  `https://fdroid.redisense.com/repo?fingerprint=006D05525E354CC86B1ED7AD1A1A338F2F5982460E60823499AD214E65619D21`
- **Updates:** Built-in updater checks GitHub Releases automatically and verifies the SHA-256 before installing. Also works with **F-Droid** and **Obtainium**.
- **Note on Play Protect:** Because RediScan is sideloaded from GitHub/F-Droid and not on the Play Store, Google Play Protect may ask to scan the APK the first time you install it.

## Why RediScan

- **Custom on-device detection:** Uses custom-trained neural models running locally on your phone's GPU (live preview + high-res still detection). Handles overlapping papers, desk edges, receipts, and slightly curved pages without guessing randomly.
- **4-point crop or freeform mask crop:** Switch between standard perspective crop and mask crop when a page isn't a clean rectangle.
- **Readable scans without wrecking text:** Clean Document filter removes shadows and uneven lighting while keeping handwriting, stamps, and fine print sharp.
- **Full camera control:** Pick capture resolution (up to 50MP on supported phones), flash, auto-capture, and alignment guides.
- **Optimized for foldables:** Adapts cleanly between cover screens and unfolded inner displays — no stretched previews or awkward phone-only layouts on large screens.
- **Multi-page workflow:** Scan batches, import existing photos or PDFs, drag to reorder pages, rotate, retake, or re-detect anytime.
- **Signatures:** Draw and save signatures, then place, resize, and rotate them directly on pages.
- **Your files stay yours:** Everything is saved locally in `Android/media/com.redisense.rediscan/` (no All Files Access permission needed). Optional sync uses your own Google Drive or Nextcloud — nothing goes through a third-party server.
- **Zero bloat:** No ads, no analytics, no telemetry, no watermarks, no paywalls.

## Permissions

- **Camera:** Scanning documents.
- **Internet:** Only for optional Google Drive / Nextcloud sync and checking GitHub Releases for app updates. Scanning and processing run 100% offline.
- **Notifications (optional):** Download progress for app updates and sync status.
- **Install unknown apps (optional):** Only if you use the built-in updater.
- **No All Files Access.** No contacts, location, or background tracking.

## Verification

All official APKs are signed with the same release key:

- **Signing certificate SHA-256:** `fd36e2729c026c3a66e6b06d7ebaa6d1d5fac39f520068ee510e865f573af6bc`
- Each release includes a `manifest.json` with the APK SHA-256 hash.

## License

This source code is made available under the [PolyForm Shield License 1.0.0](LICENSE.md). You may view, build, modify, and use it for personal and work purposes, but you may not use it to provide a competing document scanning app or service.

The proprietary trained neural network models shipped in official RediScan releases are not included in this repository and are not covered by PolyForm Shield 1.0.0. See [NOTICE.md](NOTICE.md).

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

## Feedback & Bugs

Open an issue on this repository with your phone model, Android version, and what went wrong.
