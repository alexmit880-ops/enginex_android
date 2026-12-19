import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
}

// Подпись релиза: keystore и пароли — вне репозитория (%USERPROFILE%\.enginex\keystore.properties).
// Нет файла — release собирается неподписанным (как раньше).
val releaseKeystoreProps = Properties().apply {
    val f = file("${System.getProperty("user.home")}/.enginex/keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
val hasReleaseSigning = releaseKeystoreProps.containsKey("storeFile")

android {
    namespace = "com.subq.enginex"
    compileSdk = 37
    ndkVersion = "28.2.13676358"
    useLibrary("android.car")

    defaultConfig {
        applicationId = "com.subq.enginex"
        minSdk = 26
        targetSdk = 36
        versionCode = 153
        versionName = "0.3.28"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // Две дистрибуции из одного кода:
    //  full  — sideload/полная: YouTube через NewPipeExtractor (GPL-3.0, исходники открыты);
    //  store — закрытая сборка без GPL-кода и YouTube-экстрактора (радио, IPTV, локальные файлы).
    flavorDimensions += "dist"
    productFlavors {
        create("full") {
            dimension = "dist"
        }
        create("store") {
            dimension = "dist"
        }
    }

    // Нативный слой лицензии Pro (libexguard.so): SHA-256 + micro-ecc P-256.
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "4.1.2"
        }
    }

    // инструментальные тесты гоняем на release-подписи, чтобы ставить только
    // тестовый APK поверх уже установленного приложения без переустановки
    testBuildType = "release"

    signingConfigs {
        create("release") {
            if (hasReleaseSigning) {
                storeFile = file(releaseKeystoreProps.getProperty("storeFile"))
                storePassword = releaseKeystoreProps.getProperty("storePassword")
                keyAlias = releaseKeystoreProps.getProperty("keyAlias")
                keyPassword = releaseKeystoreProps.getProperty("keyPassword")
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            if (hasReleaseSigning) signingConfig = signingConfigs.getByName("release")
        }
    }
    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
    lint {
        // media3 помечает @UnstableApi многие стабильно работающие API;
        // это opt-in-шум, а не дефект. Остальные проверки остаются включены.
        disable += "UnsafeOptInUsageError"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(files("libs/aauto.aar"))
    implementation(libs.androidx.core.ktx)
    implementation("org.jetbrains.kotlin:kotlin-stdlib:2.5.0")
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.exoplayer.hls)
    implementation("androidx.media3:media3-exoplayer-dash:1.11.1")
    implementation("androidx.media3:media3-datasource-okhttp:1.11.1")
    implementation(libs.media3.ui)
    implementation(libs.media3.session)
    implementation(libs.media3.common)
    implementation("io.coil-kt:coil:2.7.0")
    implementation("org.videolan.android:libvlc-all:3.7.8")
    implementation("androidx.car.app:app:1.4.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // NewPipeExtractor (GPL-3.0) — только в full; store-сборка без него.
    add("fullImplementation", "com.github.TeamNewPipe:NewPipeExtractor:v0.24.8")
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.media)
}
