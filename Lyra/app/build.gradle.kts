plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.yunting.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.yunting.app"
        minSdk = 26
        targetSdk = 34
        versionCode = 90
        versionName = "2.6.30"
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
        resourceConfigurations += listOf("zh", "en")
    }

    signingConfigs {
        // 固定发布签名（随仓库公开，保证每个版本签名一致、可覆盖安装升级）
        create("lyra") {
            storeFile = rootProject.file("keystore/lyra.p12")
            storePassword = "lyra123456"
            keyAlias = "lyra"
            keyPassword = "lyra123456"
            storeType = "PKCS12"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("lyra")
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
    implementation("androidx.swiperefreshlayout:swiperefreshlayout:1.1.0")
    implementation("com.google.zxing:core:3.5.3")
    implementation("com.github.QWEA0:liquidglass:v2.0.11")
    implementation("androidx.media3:media3-exoplayer:1.4.1")
    implementation("com.github.naman14:TAndroidLame:1.1") {
        exclude(group = "com.android.support")
    }
}
