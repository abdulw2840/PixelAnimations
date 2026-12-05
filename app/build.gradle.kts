plugins {
    id("com.android.application")
}

// Build 28: runtime Binder transaction-name and structured hook-install diagnostics.
android {
    namespace = "app.pixelanimations"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.pixelanimations"
        minSdk = 26
        targetSdk = 36
        versionCode = 11
        versionName = "0.2.9"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    sourceSets {
        getByName("main") {
            java.srcDirs("src/main/java", "../module/src/main/java")
            resources.srcDirs("src/main/resources", "../module/src/main/resources")
        }
    }

    packaging {
        resources {
            merges += "META-INF/xposed/*"
        }
    }

    buildTypes {
        debug { isMinifyEnabled = false }
        release { isMinifyEnabled = false }
    }
}

dependencies {
    compileOnly("io.github.libxposed:api:102.0.0")
}
