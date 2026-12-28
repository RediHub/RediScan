import java.io.File
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.hilt)
    alias(libs.plugins.ksp)
}

android {
    namespace = "com.redisense.rediscan.app"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.redisense.rediscan"
        minSdk = 26
        targetSdk = 37
        val cameraPrototype = providers.gradleProperty("experimentalSamsungStreams").orElse("false").get() == "true"
        val pixelPrototype = providers.gradleProperty("experimentalPixelCapture").orElse("true").get() == "true"
        val meteringDiagnostic = providers.gradleProperty("diagnosticContinuous50Metering").orElse("false").get() == "true"
        val plainPreviewDiagnostic = providers.gradleProperty("diagnosticPlain50Preview").orElse("false").get() == "true"
        val closedHandoffDiagnostic = providers.gradleProperty("diagnosticClosed50Handoff").orElse("false").get() == "true"
        val a55YuvSessionProbe = providers.gradleProperty("diagnosticA55YuvSessionProbe").orElse("false").get() == "true"
        require(!meteringDiagnostic || (cameraPrototype && pixelPrototype)) {
            "The 50MP metering diagnostic requires both experimental capture build flags"
        }
        require(!plainPreviewDiagnostic || (cameraPrototype && pixelPrototype)) {
            "The 50MP preview diagnostic requires both experimental capture build flags"
        }
        require(!closedHandoffDiagnostic || (cameraPrototype && pixelPrototype && plainPreviewDiagnostic)) {
            "The 50MP closure diagnostic requires both capture flags and the plain preview diagnostic"
        }
        require(!a55YuvSessionProbe || (cameraPrototype && pixelPrototype)) {
            "The A55 YUV session probe requires both experimental capture build flags"
        }
        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    val appVersionCode = 233
    val baseVersionName = "V5.3-R233"

    defaultConfig {
        buildConfigField("String", "STILL_DETECTOR_VERSION", "\"5.3\"")
        buildConfigField("String", "LIVE_DETECTOR_VERSION", "\"5.3\"")
        buildConfigField("String", "UI_VERSION", "\"3.4\"")
    }

    flavorDimensions += "tier"
    productFlavors {
        create("standard") {
            dimension = "tier"
            versionCode = appVersionCode
            versionName = baseVersionName
            resValue("string", "app_name", "RediScan")
        }
        create("lite") {
            dimension = "tier"
            versionCode = appVersionCode
            versionName = "$baseVersionName-LITE"
            resValue("string", "app_name", "RediScan Lite")
        }
    }

    val keystorePropsFile = System.getenv("REDISCAN_KEYSTORE_PROPERTIES")?.let(::File)
    val hasReleaseKeystore = keystorePropsFile?.isFile == true

    signingConfigs {
        if (hasReleaseKeystore) {
            val props = Properties().apply { keystorePropsFile!!.inputStream().use(::load) }
            create("release") {
                storeFile = File(props.getProperty("storeFile"))
                storePassword = props.getProperty("storePassword")
                keyAlias = props.getProperty("keyAlias")
                keyPassword = props.getProperty("keyPassword")
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("debug")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (hasReleaseKeystore) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
        resValues = true
    }
}

dependencies {
    implementation(project(":feature:capture"))
    implementation(project(":feature:library"))
    implementation(project(":feature:export"))
    implementation(project(":feature:search"))
    implementation(project(":core:storage"))
    implementation(project(":core:data"))
    implementation(project(":core:ui"))
    implementation(project(":sync:gdrive"))
    implementation(project(":sync:webdav"))

    implementation(libs.core.ktx)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.navigation.compose)
    implementation(libs.kotlinx.serialization.json)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.extended)
    debugImplementation(libs.compose.ui.tooling)
    implementation(libs.compose.ui.tooling.preview)

    implementation(libs.hilt.android)
    implementation(libs.hilt.lifecycle.viewmodel.compose)
    ksp(libs.hilt.compiler)
    ksp(libs.hilt.androidx.compiler)

    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.hilt.work)
    implementation(libs.lifecycle.process)

    testImplementation(libs.junit)
}
