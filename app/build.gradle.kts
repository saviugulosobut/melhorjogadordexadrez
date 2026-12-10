plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}

android {
    namespace = "com.example.chessoverlay"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.example.chessoverlay"
        minSdk = 26
        targetSdk = 34
        versionCode = 50
        versionName = "5.0"
        ndk { abiFilters += "arm64-v8a" }
    }
    buildTypes {
        release {
            // APK "release" (não depurável) roda bem mais rápido que o debug.
            // Assinado com a chave de debug só para poder instalar direto no celular.
            isMinifyEnabled = false
            isDebuggable = false
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    // necessário para executar o libstockfish.so a partir do nativeLibraryDir
    packaging { jniLibs { useLegacyPackaging = true } }
}
