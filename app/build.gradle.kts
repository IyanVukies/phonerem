plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    testOptions { unitTests.isIncludeAndroidResources = true }
    namespace = "com.pengingat.jadwal"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.pengingat.jadwal"
        minSdk = 27
        targetSdk = 35
        versionCode = 23
        versionName = "2.10"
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

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
}
