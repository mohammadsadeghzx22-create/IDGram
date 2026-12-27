plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.idgram.app"
    compileSdk = 36
    ndkVersion = "26.3.11579264"

    defaultConfig {
        applicationId = "com.idgram.app"
        minSdk = 24
        targetSdk = 35
        versionCode = 3
        versionName = "1.2.0-tdlib-1.8.73"
        ndk {
            abiFilters += "arm64-v8a"
        }
        buildConfigField("int", "TELEGRAM_API_ID", "37697465")
        buildConfigField("String", "TELEGRAM_API_HASH", "\"a063a095c895f13c9434d12d8b8f202a\"")
    }

    buildFeatures {
        buildConfig = true
    }

    sourceSets["main"].jniLibs.srcDir("src/main/jniLibs")

    buildTypes {
        release {
            isMinifyEnabled = false
        }
        debug {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    // Java Client.java, generated TdApi.java and libtdjni.so are all built
    // from the same official TDLib 1.8.73 commit by the CI workflow.
    implementation("androidx.security:security-crypto:1.1.0")
}
