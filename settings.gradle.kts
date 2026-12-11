pluginManagement {
    repositories {
        google()
        // Google's mirror of Maven Central first: Central rate-limits shared CI runners (HTTP 429).
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
        gradlePluginPortal()
    }
    plugins {
        id("com.android.application") version "8.13.0"
        id("org.jetbrains.kotlin.android") version "2.2.20"
        id("org.jetbrains.kotlin.jvm") version "2.2.20"
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        // Google's mirror of Maven Central first: Central rate-limits shared CI runners (HTTP 429).
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
        // The Insta360 CameraSDK lives in a private Maven repo whose URL and
        // credentials come with the SDK approval. See docs/INSTA360_SDK.md.
        val insta360Repo = providers.gradleProperty("insta360.maven.url").orNull
        if (insta360Repo != null) {
            maven {
                url = uri(insta360Repo)
                credentials {
                    username = providers.gradleProperty("insta360.maven.user").orNull
                    password = providers.gradleProperty("insta360.maven.password").orNull
                }
            }
        }
    }
}

rootProject.name = "Alert360"

// Pure Kotlin/JVM logic: geometry, tracking, alert policy, .insv parsing.
// Builds and tests anywhere with a JDK.
include(":core")

// The Android app needs the Android SDK. Skip it on machines without one
// (for example a plain JVM box running only the core tests).
val hasAndroidSdk = System.getenv("ANDROID_HOME") != null ||
    System.getenv("ANDROID_SDK_ROOT") != null ||
    file("local.properties").let { it.exists() && it.readText().contains("sdk.dir") }
if (hasAndroidSdk) {
    include(":app")
} else {
    logger.lifecycle("Alert360: no Android SDK found, building :core only")
}
