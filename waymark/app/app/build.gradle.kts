plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "com.ike.waymark"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.ike.waymark"
        minSdk = 26
        targetSdk = 34
        versionCode = 4
        versionName = "1.3"
        // Phones are arm64. The pretend phone used for testing is x86_64.
        ndk { abiFilters += (project.findProperty("abi") as String? ?: "arm64-v8a") }
    }

    // Built without a signature. The key is kept off GitHub and added afterwards.
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    packaging {
        jniLibs {
            useLegacyPackaging = true
            excludes += listOf("**/libsherpa-onnx-c-api.so", "**/libsherpa-onnx-cxx-api.so")
        }
    }
    lint {
        checkReleaseBuilds = false
    }
}

dependencies {
    // The natural voice: sherpa-onnx (Apache 2.0), fetched by the build, not kept in this repository
    implementation(files("libs/sherpa-onnx.aar"))
    implementation("org.jetbrains.kotlin:kotlin-stdlib:2.2.20")
}
