plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.grooveandridge.pettycash"

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.grooveandridge.pettycash"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.grooveandridge.pettycash"
        minSdk = 23
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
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
    implementation("androidx.core:core-ktx:1.15.0")

    // Google Sign-In and authentication
    implementation("com.google.android.gms:play-services-auth:21.3.0")
}
    compileSdk = 35

    defaultConfig {
        applicationId = "com.grooveandridge.pettycash"
        minSdk = 23
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"

^    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
}


implementation("com.google.android.gms:play-services-auth:21.3.0")

