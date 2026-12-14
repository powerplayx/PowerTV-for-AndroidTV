plugins {
    id("com.android.application")
}

android {
    namespace = "com.powerplayx.powertv"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.powerplayx.powertv"
        minSdk = 23
        targetSdk = 35
        versionCode = 15
        versionName = "2.0.15"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
        }
    }
}
