plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "vn.binhoi.r1"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.binhoi.r1"
        minSdk = 22
        targetSdk = 34
        versionCode = 3
        versionName = "2.3"

        ndk {
            abiFilters += listOf("armeabi-v7a")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    packaging {
        jniLibs {
            excludes += listOf("**/librknnrt.so")
        }
        resources {
            excludes += listOf("META-INF/LICENSE*", "META-INF/NOTICE*")
        }
    }
}

dependencies {
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs_nio:2.0.4")
    implementation(files("libs/sherpa-onnx.aar"))
    implementation("org.conscrypt:conscrypt-android:2.5.2")
    implementation("com.github.teamnewpipe:newpipeextractor:v0.27.1")
}
