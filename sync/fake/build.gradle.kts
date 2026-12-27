plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.redisense.rediscan.sync.fake"
    compileSdk = 37

    defaultConfig {
        minSdk = 26
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(project(":core:sync"))

    implementation(libs.core.ktx)
    implementation(libs.coroutines.core)

    testImplementation(libs.junit)
    testImplementation(libs.coroutines.core)
    testImplementation(libs.kotlinx.serialization.json)
}
