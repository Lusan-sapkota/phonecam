import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Release key details live in android/keystore.properties, kept out of git.
val keystore = rootProject.file("keystore.properties").takeIf { it.exists() }
    ?.let { f -> Properties().apply { f.inputStream().use { load(it) } } }

android {
    namespace = "com.lusansapkota.phonecam"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.lusansapkota.phonecam"
        minSdk = 31
        targetSdk = 36
        versionCode = 2
        versionName = "0.2.0"
    }

    signingConfigs {
        if (keystore != null) {
            create("release") {
                storeFile = file(keystore.getProperty("storeFile"))
                storePassword = keystore.getProperty("storePassword")
                keyAlias = keystore.getProperty("keyAlias")
                keyPassword = keystore.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            // shortcut: falls back to the debug key until keystore.properties exists, never publish those builds
            // -Punsigned leaves the APKs unsigned, to sign them by hand with apksigner
            signingConfig = if (hasProperty("unsigned")) null
            else signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    // One APK per chip type for GitHub; Play splits the App Bundle on its own.
    splits {
        abi {
            // a bundle refuses split APKs, see issuetracker.google.com/402800800
            isEnable = gradle.startParameter.taskNames.none { it.contains("bundle", ignoreCase = true) }
            reset()
            // -Pabis=arm64-v8a,x86_64 adds the emulator chip for test builds
            include(*(findProperty("abis") as String? ?: "arm64-v8a,armeabi-v7a").split(",").toTypedArray())
            isUniversalApk = true
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    // MediaPipe maps the model straight from the APK, so it must stay uncompressed
    androidResources {
        noCompress += "tflite"
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.06.00")
    implementation(composeBom)
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")

    val camerax = "1.6.0"
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-lifecycle:$camerax")
    implementation("androidx.camera:camera-view:$camerax")
    implementation("androidx.lifecycle:lifecycle-service:2.9.1")

    implementation("com.google.ai.edge.litert:litert:2.5.0")
}
