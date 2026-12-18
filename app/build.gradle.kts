import java.util.Base64
import java.util.Properties

plugins {
    id("com.android.application")
    kotlin("android")
}

val versions = Properties().apply {
    rootProject.file("versions.properties").inputStream().use { load(it) }
}
val ciVersionName: String? = System.getenv("VERSION_NAME")
val ciVersionCode: Int? = System.getenv("VERSION_CODE")?.toIntOrNull()
val keystoreB64: String? = System.getenv("KEYSTORE_BASE64")

android {
    namespace = "io.leancast.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "app.solocraft.leancast"
        minSdk = 21
        targetSdk = 28
        versionCode = ciVersionCode ?: versions.getProperty("tv.versionCode").toInt()
        versionName = ciVersionName ?: versions.getProperty("tv.versionName")
    }

    signingConfigs {
        if (!keystoreB64.isNullOrEmpty()) {
            create("ci") {
                val ksFile = rootProject.file("ci-release.keystore")
                Base64.getDecoder().decode(keystoreB64).inputStream().use { input ->
                    ksFile.outputStream().use { output -> input.copyTo(output) }
                }
                storeFile = ksFile
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS") ?: "leancast"
                keyPassword = System.getenv("KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Signed with the CI keystore when provided; otherwise falls back to
            // the debug key so the release APK is still sideloadable.
            signingConfig = if (!keystoreB64.isNullOrEmpty()) {
                signingConfigs.getByName("ci")
            } else {
                signingConfigs.getByName("debug")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }

    lint {
        // targetSdk 28 is a deliberate choice for TV sideload distribution
        // (documented in openspec design); this app is not published on Play.
        disable += "ExpiredTargetSdkVersion"
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation(project(":domain"))

    implementation("androidx.media3:media3-exoplayer:1.3.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.3.1")
    implementation("androidx.media3:media3-ui:1.3.1")

    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("androidx.exifinterface:exifinterface:1.3.7")

    testImplementation("junit:junit:4.13.2")
    testImplementation("net.sf.kxml:kxml2:2.3.0")
}
