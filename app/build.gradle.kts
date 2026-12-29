import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// Nova's own signature lives outside this project, so it can't be published by accident. Updates need the same one every time.
val signing = rootDir.resolveSibling("nova-signing/signing.properties").takeIf { it.exists() }
    ?.let { file -> Properties().apply { file.inputStream().use(::load) } }

android {
    namespace = "com.personal.nova"
    compileSdk {
        version = release(36) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "com.personal.nova"
        minSdk = 29
        targetSdk = 36
        versionCode = 5
        versionName = "2.3"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk {
            // Real phones are ARM; x86_64 is only there so the emulator works.
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        }
    }

    signingConfigs {
        if (signing != null) create("nova") {
            storeFile = rootDir.resolveSibling("nova-signing").resolve(signing.getProperty("storeFile"))
            keyAlias = signing.getProperty("keyAlias")
            storePassword = signing.getProperty("password")
            keyPassword = signing.getProperty("password")
        }
    }

    buildTypes {
        debug {
            // -Pshrink tests the same shrinking the release build uses.
            isMinifyEnabled = project.hasProperty("shrink")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        release {
            // The Claude SDK is very large and Nova uses a small part of it.
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Without Nova's own key this falls back to this computer's test key, and a phone with the real Nova refuses it.
            signingConfig = signingConfigs.findByName("nova") ?: signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
    }
    packaging {
        // Only needed by apps written in C or C++.
        jniLibs.excludes += setOf("**/libsherpa-onnx-c-api.so", "**/libsherpa-onnx-cxx-api.so")
        resources.excludes += setOf("META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*", "META-INF/*.md", "META-INF/versions/**")
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    // Speech recognition (sherpa-onnx 2.0.4, Apache 2.0). It isn't on Maven, so the release file is kept here.
    implementation(files("libs/sherpa-onnx-2.0.4.aar"))
    implementation(libs.anthropic.java)

    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.test.runner)
}
