plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.redisense.rediscan.core.imaging"
    compileSdk = 37
    ndkVersion = "27.0.12077973"

    defaultConfig {
        minSdk = 26

        externalNativeBuild {
            cmake {
                cppFlags += "-std=c++17"
                arguments += "-DOpenCV_ANDROID_SDK=${rootDir}/third_party/opencv-android-sdk"
                // arm64-v8a + armeabi-v7a are the device ABIs; x86_64 is for
                // emulator testing of JNI code.
                abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
            }
        }

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(libs.core.ktx)
    implementation(libs.coroutines.core)

    testImplementation(libs.junit)

    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.espresso)
}
