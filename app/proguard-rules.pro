# Release-build hardening: R8 shrink + obfuscate + Log stripping.
-renamesourcefileattribute SourceFile
-repackageclasses 'o'

# --- Diagnostic logging: strip in release, not just silence ---
# R8 dead-code-eliminates any Log.*(...) call whose (unused) int return value is discarded, and
# any string-concat/interpolation that only existed to build that log message — so this doesn't
# just quiet logcat, it removes the code. Debug builds are untouched (minifyEnabled is release-only).
-assumenosideeffects class android.util.Log {
    public static boolean isLoggable(java.lang.String, int);
    public static int v(java.lang.String, java.lang.String);
    public static int v(java.lang.String, java.lang.String, java.lang.Throwable);
    public static int d(java.lang.String, java.lang.String);
    public static int d(java.lang.String, java.lang.String, java.lang.Throwable);
    public static int i(java.lang.String, java.lang.String);
    public static int i(java.lang.String, java.lang.String, java.lang.Throwable);
    public static int w(java.lang.String, java.lang.String);
    public static int w(java.lang.String, java.lang.String, java.lang.Throwable);
    public static int w(java.lang.String, java.lang.Throwable);
    public static int e(java.lang.String, java.lang.String);
    public static int e(java.lang.String, java.lang.String, java.lang.Throwable);
}

# --- kotlinx.serialization ---
# Op (core/sync, sync-engine wire format) and AppRoute (Navigation Compose's type-safe routes)
# are both @Serializable sealed hierarchies defined in our own modules (not a published AAR with
# its own consumer-rules.pro), so R8 needs to be told explicitly not to strip/rename the generated
# $serializer companions — official kotlinx.serialization recommended ruleset, scoped to our
# root package.
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt

-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}

-keep,includedescriptorclasses class com.redisense.rediscan.**$$serializer { *; }
-keepclassmembers @kotlinx.serialization.Serializable class com.redisense.rediscan.** {
    *** Companion;
}
-keepclasseswithmembers class com.redisense.rediscan.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# --- pdfbox-android's optional JPEG2000 codec ---
# JPXFilter references com.gemalto.jp2.JP2Decoder/Encoder, an optional pdfbox-android dependency
# we never added — PdfExporter only ever writes JPEG pages (DCTDecode passthrough), never JP2.
# The class genuinely doesn't exist on the classpath; this just tells R8 that's expected.
-dontwarn com.gemalto.jp2.JP2Decoder
-dontwarn com.gemalto.jp2.JP2Encoder

# --- LiteRT 2.x (CompiledModel / MLDrift GPU JNI) ---
-keep class com.google.ai.edge.litert.** { *; }
-dontwarn com.google.ai.edge.litert.**

# --- ML Kit Text Recognition (OCR) ---
# Confirmed root cause of a release-only "OCR silently never completes" bug (debug build,
# unminified, works flawlessly): neither com.google.mlkit:text-recognition nor
# text-recognition-devanagari nor their com.google.android.gms play-services backends ship a
# proguard.txt covering their actual recognition engine classes (checked all three AARs'
# bundled proguard.txt directly — each only protects native <methods>, nothing else). ML Kit's
# on-device recognizer loads its real implementation via reflection through a small internal DI
# container (MlKitInitProvider -> ComponentRegistrar -> Component/Dependency graph).
#
# A first attempt keeping only com.google.mlkit.vision.text.** + ...gms.internal.
# mlkit_vision_text_common.** made this WORSE — a hard startup crash on every launch
# ("Unsatisfied dependency ... class wc1") instead of the original silent hang: keeping just
# zzo/zzp (this module's own DI components) let them survive far enough to attempt real
# resolution, where they then discovered their shared dependency was still stripped. Mapping
# wc1 back (app/build/outputs/mapping/release/mapping.txt) showed it's
# com.google.mlkit.common.sdkinternal.ExecutorSelector — part of com.google.mlkit:common, ML
# Kit's shared base module every vision API depends on for this same DI/executor plumbing, which
# sat entirely outside the first rule's scope. Keeping that whole base module too (not just the
# text-recognition-specific packages) is what actually closes every path through this DI graph.
-keep class com.google.mlkit.vision.text.** { *; }
-keep class com.google.mlkit.common.** { *; }
-keep class com.google.android.gms.internal.mlkit_vision_text_common.** { *; }
-keep class com.google.android.gms.internal.mlkit_common.** { *; }
-dontwarn com.google.mlkit.vision.text.**
-dontwarn com.google.mlkit.common.**
-dontwarn com.google.android.gms.internal.mlkit_vision_text_common.**
-dontwarn com.google.android.gms.internal.mlkit_common.**

# --- JNI (core/imaging) ---
# NativeImaging's `external fun`s are found by the JNI bridge (jni_bridge.cpp) via fully-qualified
# name matching (Java_com_redisense_rediscan_core_imaging_NativeImaging_...) — obfuscating this
# class/its method names would break capture/enhance/warp silently at runtime with no compile-time
# error. proguard-android-optimize.txt (see build.gradle.kts) already keeps every class with a
# native method for exactly this reason; this is just an explicit, class-specific belt-and-suspenders.
-keepclasseswithmembernames,includedescriptorclasses class com.redisense.rediscan.core.imaging.NativeImaging {
    native <methods>;
}
