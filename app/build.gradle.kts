plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}


android {
    namespace = "com.xalgo.factorytest"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.xalgo.factorytest"
        minSdk = 26
        targetSdk = 36
        versionCode = 24
        versionName = "1.0.23"
        ndk {
            abiFilters += "arm64-v8a"
        }
    }
    androidResources {
        noCompress += listOf("onnx", "bin", "mdl", "fst", "ie", "dubm", "mat", "int", "stats")
    }
    packaging {
        jniLibs {
            excludes += listOf("lib/armeabi-v7a/**", "lib/x86/**", "lib/x86_64/**")
        }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.28.0")
    implementation("com.alphacephei:vosk-android:0.3.47")
    implementation("net.java.dev.jna:jna:5.13.0@aar")
    implementation(files("libs/wuqi-opus.aar"))
    implementation(files("libs/sherpa-onnx-static-link-onnxruntime-1.13.8.aar"))
}
