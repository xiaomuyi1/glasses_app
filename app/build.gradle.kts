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
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation(files("libs/wuqi-opus.aar"))
}
