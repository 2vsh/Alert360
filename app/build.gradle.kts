plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.alert360.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.alert360.app"
        // Pixel 7 Pro ships Android 13+; 29 keeps older test phones usable.
        minSdk = 29
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk {
            // The Insta360 SDK and MediaPipe both ship 64-bit ARM; Pixel 7 Pro is arm64.
            abiFilters += listOf("arm64-v8a", "x86_64")
        }
    }

    flavorDimensions += "camera"
    productFlavors {
        // Builds without the Insta360 SDK: phone camera, USB webcam and video replay sources.
        create("oss") {
            dimension = "camera"
            isDefault = true
        }
        // Adds the Insta360 USB live source. Needs the SDK from insta360.com/sdk/apply;
        // see docs/INSTA360_SDK.md for the gradle properties to set.
        create("insta360") {
            dimension = "camera"
            applicationIdSuffix = ".insta360"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Sideload-only prototype: sign release builds with the debug key.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }

    androidResources {
        // TFLite models must stay uncompressed so they can be memory-mapped.
        noCompress += "tflite"
    }

    packaging {
        jniLibs { useLegacyPackaging = false }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

val insta360SdkVersion: String = providers.gradleProperty("insta360.sdk.version").getOrElse("1.8.0_build_11")

dependencies {
    implementation(project(":core"))

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.lifecycle:lifecycle-service:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // Phone back camera source.
    val camerax = "1.4.1"
    implementation("androidx.camera:camera-core:$camerax")
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-lifecycle:$camerax")

    // On-device vision: vehicle detector + optional police classifier/detector (LiteRT / TFLite).
    implementation("org.tensorflow:tensorflow-lite:2.16.1")
    implementation("org.tensorflow:tensorflow-lite-gpu:2.16.1")
    implementation("org.tensorflow:tensorflow-lite-gpu-api:2.16.1")
    // On-device OCR, bundled Latin model (no download at runtime).
    implementation("com.google.mlkit:text-recognition:16.0.1")

    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:rules:1.6.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("junit:junit:4.13.2")

    "insta360Implementation"("com.arashivision.sdk:sdkcamera:$insta360SdkVersion")
    "insta360Implementation"("com.arashivision.sdk:sdkmedia:$insta360SdkVersion")
}
