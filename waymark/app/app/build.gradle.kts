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
        versionCode = 1
        versionName = "1.0"
    }

    // Built without a signature. The key is kept off GitHub and added afterwards.
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    lint {
        checkReleaseBuilds = false
    }
}
