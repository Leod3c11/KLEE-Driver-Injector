plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "dev.klee.driverinjector"
    compileSdk = 35

    defaultConfig {
        applicationId = "dev.klee.driverinjector"
        minSdk = 28
        // targetSdk 28 (same as Termux) keeps untrusted_app_27 SELinux context on Android 10-16,
        // permitting no-root PRoot execution of Ubuntu 24.04 ARM64 compilers inside app storage.
        @Suppress("ExpiredTargetSdkVersion")
        targetSdk = 28
        versionCode = 18
        versionName = "1.6.5"

        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    signingConfigs {
        // Fixed deterministic sideload signing key so every CI and local release updates smoothly in-place!
        getByName("debug") {
            storeFile = file("klee_sideload.jks")
            storePassword = "klee_injector_sideload"
            keyAlias = "klee_sideload"
            keyPassword = "klee_injector_sideload"
            enableV1Signing = true
            enableV2Signing = true
            enableV3Signing = true
        }
    }

    packaging {
        jniLibs {
            // Required so AdrenoToolsProbe and bundled PRoot binaries are extracted into nativeLibraryDir.
            useLegacyPackaging = true
            // Preserve 16KB-aligned PRoot and its static ELF loader byte-for-byte.
            keepDebugSymbols += listOf("**/libproot.so", "**/libproot_loader.so")
            // Keep unpatched libklee_vk_wrapper.so OUT of nativeLibraryDir (hookLibDir) so linker
            // can never accidentally fall back to an unpatched template; loaded from .bin resource instead!
            excludes += "**/libklee_vk_wrapper.so"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures {
        compose = true
    }
}

dependencies {
    implementation(project(":vkbridge"))
    implementation(project(":vkpatcher"))

    implementation(platform("androidx.compose:compose-bom:2025.01.00"))
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.github.topjohnwu.libsu:core:6.0.0")
    debugImplementation("androidx.compose.ui:ui-tooling")
}
