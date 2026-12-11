plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.nsjzj.privategallery"
    compileSdk = 35

    signingConfigs {
        create("galleryDebug") {
            storeFile = file("signing/private-gallery-debug.keystore")
            storePassword = "privategallery-dev-key"
            keyAlias = "privategallery"
            keyPassword = "privategallery-dev-key"
        }
    }

    defaultConfig {
        // A fresh package keeps existing 1.2.x installs and their local media untouched.
        applicationId = "com.nsjzj.privategallery.next2"
        minSdk = 26
        targetSdk = 35
        versionCode = 2
        versionName = "1.3.1"
    }

    buildTypes {
        getByName("debug") {
            signingConfig = signingConfigs.getByName("galleryDebug")
        }
    }

    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    androidTestImplementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    debugImplementation("androidx.compose.ui:ui-tooling")
}
