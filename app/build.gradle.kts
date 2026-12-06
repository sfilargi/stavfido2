import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
}

// Release signing (README "Release and StavStore"): stavfido2/release sets these; without them assembleRelease
// gives an unsigned APK.
val releaseKeystore: String? = System.getenv("STAVFIDO2_KEYSTORE")

android {
    namespace = "org.stavkey.fido2"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "org.stavkey.fido2"
        minSdk = 34
        targetSdk = 37
        versionCode = 2
        versionName = "0.1.1"
    }

    signingConfigs {
        if (releaseKeystore != null) {
            create("release") {
                storeFile = file(releaseKeystore)
                storePassword = System.getenv("STAVFIDO2_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("STAVFIDO2_KEY_ALIAS")
                keyPassword = System.getenv("STAVFIDO2_KEYSTORE_PASSWORD") // PKCS12: key password = store password
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (releaseKeystore != null) signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin {
        compilerOptions {
            jvmTarget = JvmTarget.JVM_17
        }
    }

    lint {
        warningsAsErrors = false
        abortOnError = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = false
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.credentials)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.material)
    testImplementation(libs.junit)
    testImplementation(libs.json)
}
