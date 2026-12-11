plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.dreamfly.hookit.runtime"
    compileSdk = 37
    ndkVersion = "28.0.13004108"
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt"); version = "3.22.1" } }
    defaultConfig {
        minSdk = 31
        ndk { abiFilters += listOf("armeabi-v7a", "arm64-v8a") }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(project(":core"))
    implementation(project(":platform"))
    // No JSON parser: the WPS privilege DTOs bind through @SerializedName, so a handwritten JSON
    // payload silently deserializes into an all-zero object. They are built field by field instead.
    testImplementation(libs.junit)
}
