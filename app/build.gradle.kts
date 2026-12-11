import com.android.build.api.variant.CanMinifyAndroidResourcesBuilder

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.ksp)
}

android {
    namespace = "com.dreamfly.hookit"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }
    // Use the same toolchain as :runtime for native packaging and symbol stripping.
    ndkVersion = "28.0.13004108"

    defaultConfig {
        applicationId = "com.dreamfly.hookit"
        minSdk = 31
        targetSdk = 36
        ndk { abiFilters += listOf("armeabi-v7a", "arm64-v8a") }
        versionCode = 26121201
        versionName = "1.0"
        buildConfigField("String", "MIUIX_VERSION", "\"${libs.versions.miuix.get()}\"")
        buildConfigField("String", "YUKI_VERSION", "\"${libs.versions.yuki.get()}\"")

    }

    buildTypes {
        release {
            optimization {
                enable = true
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    buildFeatures { compose = true; buildConfig = true }
    packaging { jniLibs { useLegacyPackaging = false } }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

androidComponents {
    beforeVariants(selector().withBuildType("release")) { variant ->
        (variant as? CanMinifyAndroidResourcesBuilder)?.shrinkResources = true
    }
}

dependencies {
    implementation(project(":core"))
    implementation(project(":platform"))
    implementation(project(":adapter-dexkit"))
    implementation(project(":runtime"))
    implementation(libs.activity.compose)
    implementation(libs.compose.foundation)
    implementation(libs.compose.ui)
    implementation(libs.miuix.ui)
    implementation(libs.miuix.preference)
    implementation(libs.miuix.icons)
    implementation(libs.miuix.blur)
    implementation(libs.miuix.glass)
    implementation(libs.yuki.core)
    implementation(libs.yuki.runtime)
    implementation(libs.xposed.service)
    compileOnly(libs.xposed.api)
    ksp(libs.yuki.compiler)
    testImplementation(libs.junit)
    testImplementation(libs.xposed.api)
}
