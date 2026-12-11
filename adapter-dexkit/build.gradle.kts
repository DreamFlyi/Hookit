plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.dreamfly.hookit.adapter.dexkit"
    compileSdk = 37
    defaultConfig { minSdk = 31 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    api(project(":core"))
    implementation(libs.dexkit)
    testImplementation(libs.junit)
}
