plugins {
    id("com.android.application")
    kotlin("android")
}

android {
    namespace = "io.leancast.phone"
    compileSdk = 34
    defaultConfig {
        applicationId = "app.solocraft.leancast.phone"
        minSdk = 26
        targetSdk = 34
        versionCode = 9
        versionName = "0.6.1"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
