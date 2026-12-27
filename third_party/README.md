# third_party/opencv-android-sdk

Vendored, trimmed OpenCV 5 Android SDK — **not committed to git** (see
`.gitignore`). Reproduce it with the steps below when missing (fresh clone, CI,
etc.).

We statically link **`core`, `imgproc`, `geometry`, `features`, `calib`, and
`imgcodecs`** (no Java bindings / `libopencv_java*.so`). `imgcodecs` is linked
specifically for `cv::imencode(".jpg", ...)`. Everything is consumed via
CMake's native static-link path.

## Fetch

```bash
curl -sL -o /tmp/opencv-android-sdk.zip \
  "https://github.com/opencv/opencv/releases/download/5.0.0/opencv-5.0.0-android-sdk-16kb-page-fix.zip"
unzip -q /tmp/opencv-android-sdk.zip -d /tmp/opencv-full
```

The `16kb-page-fix` variant aligns native libraries to 16 KB pages as required
by Google Play (Nov 2025+). Combined with the explicit linker flags in
`core/imaging/src/main/cpp/CMakeLists.txt`, this keeps builds compliant even on
NDK 27.

## Trim

Only three subdirectories of `sdk/native/` are needed:

- `jni/` — headers + `OpenCVConfig.cmake` (what `find_package(OpenCV)` reads)
- `staticlibs/` — per-module static archives (`libopencv_core.a`,
  `libopencv_imgproc.a`, etc.)
- `3rdparty/` — static deps `OpenCVModules.cmake` transitively requires
  (`libcpufeatures`, `tbb`, `tegra_hal`, `kleidicv*`, etc.)

Everything else (`sdk/java/`, `sdk/native/libs/`, `samples/`, docs, `bin/`) is
dropped.

`core/imaging/build.gradle.kts` enables `arm64-v8a`, `armeabi-v7a`, and
`x86_64` (for emulator JNI testing), so keep those three ABIs and drop only
32-bit `x86`:

```bash
SRC=/tmp/opencv-full/OpenCV-android-sdk/sdk/native
DST=third_party/opencv-android-sdk/sdk/native
mkdir -p "$DST"
cp -r "$SRC/jni" "$SRC/staticlibs" "$SRC/3rdparty" "$DST/"
rm -rf "$DST/staticlibs/x86" "$DST/3rdparty/libs/x86" "$DST/jni/abi-x86"
rm -rf /tmp/opencv-android-sdk.zip /tmp/opencv-full
```

## Stub `sdk/native/libs/<abi>/libopencv_java5.so`

`OpenCVModules.cmake` declares an imported target for `opencv_java` even when
only static C++ components are requested, and CMake checks that its path exists
at configure time. Create zero-byte placeholders so configure passes without
shipping the Java bindings `.so`:

```bash
mkdir -p third_party/opencv-android-sdk/sdk/native/libs/{arm64-v8a,armeabi-v7a,x86_64}
touch third_party/opencv-android-sdk/sdk/native/libs/arm64-v8a/libopencv_java5.so
touch third_party/opencv-android-sdk/sdk/native/libs/armeabi-v7a/libopencv_java5.so
touch third_party/opencv-android-sdk/sdk/native/libs/x86_64/libopencv_java5.so
```

Note: `app/build.gradle.kts` filters the packaged APK to `arm64-v8a` only.
