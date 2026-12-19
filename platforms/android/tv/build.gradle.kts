plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
}

android {
    namespace = "com.garickbox.igruxa2.tv"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.garickbox.igruxa2.tv"
        minSdk = 26
        targetSdk = 35
        versionCode = providers.gradleProperty("armsx2.versionCode").orNull?.toInt() ?: 200
        versionName = providers.gradleProperty("armsx2.versionName").orNull ?: "2.0.0"

        ndk {
            abiFilters += listOf("armeabi-v7a", "arm64-v8a")
        }
    }

    val ksPath = System.getenv("IGRUXA_KEYSTORE_PATH")?.takeIf { it.isNotBlank() && file(it).isFile }
    signingConfigs {
        if (ksPath != null) {
            create("release") {
                storeFile = file(ksPath)
                storePassword = System.getenv("IGRUXA_KEYSTORE_PASS")
                keyAlias = System.getenv("IGRUXA_KEY_ALIAS")
                keyPassword = System.getenv("IGRUXA_KEY_PASS")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            isShrinkResources = false
            signingConfig = if (ksPath != null) signingConfigs.getByName("release") else signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }
}

composeCompiler {
    includeComposeMappingFile.set(false)
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.material3)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.streamWebrtc)
}
