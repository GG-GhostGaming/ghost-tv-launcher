plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val haveKs = System.getenv("HAVE_KS") == "true"

android {
    namespace = "online.ghostnode.tvlauncher"
    compileSdk = 34

    defaultConfig {
        applicationId = "online.ghostnode.tvlauncher"
        minSdk = 28
        targetSdk = 34
        versionCode = (System.getenv("VERSION_CODE") ?: "1").toInt()
        versionName = "0.2." + (System.getenv("VERSION_CODE") ?: "0")
    }

    signingConfigs {
        if (haveKs) {
            create("release") {
                storeFile = file("../release.jks")
                storePassword = System.getenv("SIGNING_STORE_PASSWORD")
                keyAlias = "ghosttv"
                keyPassword = System.getenv("SIGNING_STORE_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (haveKs) signingConfigs.getByName("release") else signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
}
