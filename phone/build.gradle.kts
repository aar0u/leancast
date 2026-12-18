import java.util.Properties

plugins {
    id("com.android.application")
    kotlin("android")
}

val versions = Properties().apply {
    rootProject.file("versions.properties").inputStream().use { load(it) }
}

android {
    namespace = "io.leancast.phone"
    compileSdk = 34
    defaultConfig {
        applicationId = "app.solocraft.leancast.phone"
        minSdk = 26
        targetSdk = 34
        versionCode = System.getenv("PHONE_VERSION_CODE")?.toInt() ?: versions.getProperty("phone.versionCode").toInt()
        versionName = System.getenv("PHONE_VERSION_NAME") ?: versions.getProperty("phone.versionName")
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
