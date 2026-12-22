plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val haveKs = System.getenv("HAVE_KS") == "true"

// Ghost Remote: the phone companion app for Ghost TV (remote buttons, typing, clipboard,
// media controls in the phone's notifications). Talks to the TV's RemoteServer.
android {
    namespace = "online.ghostnode.tvremote"
    compileSdk = 34

    defaultConfig {
        applicationId = "online.ghostnode.tvremote"
        minSdk = 26
        targetSdk = 34
        versionCode = (System.getenv("VERSION_CODE") ?: "1").toInt()
        versionName = "0.1." + (System.getenv("VERSION_CODE") ?: "0")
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
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = if (haveKs) signingConfigs.getByName("release") else signingConfigs.getByName("debug")
        }
    }

    buildFeatures { compose = true }
    composeOptions { kotlinCompilerExtensionVersion = "1.5.14" }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation(platform("androidx.compose:compose-bom:2024.09.03"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
}
