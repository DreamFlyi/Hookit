import com.android.build.api.variant.CanMinifyAndroidResourcesBuilder

plugins { alias(libs.plugins.android.application) }
android {
    namespace = "com.dreamfly.hookit.demo"
    compileSdk = 37
    defaultConfig {
        applicationId = "com.dreamfly.hookit.demo"
        minSdk = 31
        targetSdk = 36
        versionCode = providers.gradleProperty("demoRevision").getOrElse("1").toInt()
        versionName = "1.${versionCode}"
        buildConfigField("int", "REVISION", versionCode.toString())
    }
    buildFeatures { buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildTypes {
        release {
            optimization { enable = true }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
}

androidComponents {
    beforeVariants(selector().withBuildType("release")) { variant ->
        (variant as? CanMinifyAndroidResourcesBuilder)?.shrinkResources = true
    }
}
