// USB-serial drivers (see README.md). The root project sets the plugin versions.
plugins {
    id("com.android.library")
}

android {
    namespace = "com.hoho.android.usbserial"
    compileSdk = 37
    buildToolsVersion = "37.0.0"

    defaultConfig {
        minSdk = 26
        consumerProguardFiles("consumer-rules.pro")
    }

    // The drivers read BuildConfig.DEBUG.
    buildFeatures { buildConfig = true }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // Sources of others, as they came.
    lint { abortOnError = false }
}

dependencies {
    implementation("androidx.annotation:annotation:1.9.1")
}
