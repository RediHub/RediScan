plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.hilt)
    alias(libs.plugins.ksp)
}

android {
    namespace = "com.redisense.rediscan.feature.capture"
    compileSdk = 37

    defaultConfig {
        minSdk = 26
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Explicit opt-in build only. Normal debug/release builds never attempt vendor streams.
        buildConfigField("boolean", "EXPERIMENTAL_SAMSUNG_STREAMS",
            providers.gradleProperty("experimentalSamsungStreams").orElse("false").get())
        buildConfigField("boolean", "EXPERIMENTAL_PIXEL_CAPTURE",
            providers.gradleProperty("experimentalPixelCapture").orElse("true").get())
        // One-factor 50MP sequencing comparison; never enabled in ordinary builds.
        buildConfigField("boolean", "DIAGNOSTIC_CONTINUOUS_50_METERING",
            providers.gradleProperty("diagnosticContinuous50Metering").orElse("false").get())
        // Independent comparison: bypass AUTO extensions only for eligible 50MP preview.
        buildConfigField("boolean", "DIAGNOSTIC_PLAIN_50_PREVIEW",
            providers.gradleProperty("diagnosticPlain50Preview").orElse("false").get())
        // Require raw device closure before the eligible 50MP one-shot handoff.
        buildConfigField("boolean", "DIAGNOSTIC_CLOSED_50_HANDOFF",
            providers.gradleProperty("diagnosticClosed50Handoff").orElse("false").get())
        // A55-only public-camera query; no session is created without a positive result.
        buildConfigField("boolean", "DIAGNOSTIC_A55_YUV_SESSION_PROBE",
            providers.gradleProperty("diagnosticA55YuvSessionProbe").orElse("false").get())
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    flavorDimensions += "tier"
    productFlavors {
        create("standard") {
            dimension = "tier"
        }
        create("lite") {
            dimension = "tier"
        }
    }
}

dependencies {
    implementation(project(":core:ocr"))
    // api, not implementation: Quad is part of this module's public surface
    // (CaptureScreenState.CornerAdjust.quad, the onQuadChanged callback
    // signature) — consumers like :app need to see it too.
    api(project(":core:imaging"))
    implementation(project(":core:storage"))
    implementation(project(":core:data"))
    implementation(project(":core:ui"))

    implementation(libs.core.ktx)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material.icons.extended)

    implementation(libs.exifinterface)
    implementation(libs.coil.compose)
    implementation(libs.litert)
    implementation(libs.litert.gpu)

    implementation(libs.coroutines.core)
    implementation(libs.coroutines.android)

    implementation(libs.hilt.android)
    implementation(libs.hilt.lifecycle.viewmodel.compose)
    ksp(libs.hilt.compiler)
    ksp(libs.hilt.androidx.compiler)

    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.espresso)
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
