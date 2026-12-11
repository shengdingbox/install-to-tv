import java.util.Properties

import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// 发布签名：把 keystore.properties 放在项目根目录（已在 .gitignore 中），内容形如：
//   storeFile=/绝对路径/release.jks
//   storePassword=******
//   keyAlias=******
//   keyPassword=******
// 版本号可被命令行覆盖（CI 用）：gradle :app:assembleRelease -PversionCode=19 -PversionName=1.18
val versionCodeOverride = (findProperty("versionCode") as String?)?.toIntOrNull()
val versionNameOverride = findProperty("versionName") as String?

val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProperties = Properties().apply {
    if (keystorePropertiesFile.exists()) {
        keystorePropertiesFile.inputStream().use { load(it) }
    }
}

android {
    namespace = "com.tv.adbinstall"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.tv.adbinstall"
        minSdk = 21
        targetSdk = 28
        versionCode = versionCodeOverride ?: 19
        versionName = versionNameOverride ?: "1.18"
    }

    signingConfigs {
        if (keystorePropertiesFile.exists()) {
            create("release") {
                storeFile = file(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (keystorePropertiesFile.exists()) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }

    lint {
        abortOnError = false
    }

    // 不要往 APK 里塞依赖信息文件
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test:core:1.6.1")
    testImplementation("com.google.zxing:core:3.5.4")
}
