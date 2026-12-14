plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.pengingat.jadwal"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.pengingat.jadwal"
        minSdk = 27
        targetSdk = 35
        versionCode = 18
        versionName = "2.7.2"
    }

    // Keystore tetap supaya update APK berikutnya bisa langsung di-install di atas versi lama.
    signingConfigs {
        create("release") {
            storeFile = file("../keystore/release.jks")
            storePassword = "pengingat123"
            keyAlias = "pengingat"
            keyPassword = "pengingat123"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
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
