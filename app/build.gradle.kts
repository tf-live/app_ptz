import java.util.Base64
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// A chave de assinatura fica guardada em texto (tfptz-debug.keystore.b64) e é montada aqui.
// Chave fixa = cada versão nova instala por cima da anterior, sem desinstalar.
val keystoreFile = file("tfptz-debug.keystore")
val keystoreText = file("tfptz-debug.keystore.b64")
if (!keystoreFile.exists() && keystoreText.exists()) {
    keystoreFile.writeBytes(Base64.getMimeDecoder().decode(keystoreText.readText()))
}

android {
    namespace = "br.com.tfeventos.ptz"
    compileSdk = 36

    defaultConfig {
        applicationId = "br.com.tfeventos.ptz"
        minSdk = 26
        targetSdk = 34
        // cada build do GitHub Actions vira uma versão nova (build 2 = 1.2, build 3 = 1.3...)
        val buildNumber = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1
        versionCode = buildNumber
        versionName = "1.$buildNumber"
    }

    signingConfigs {
        getByName("debug") {
            storeFile = keystoreFile
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            // Versão "release" (mais rápida que a debug), assinada com a chave fixa acima.
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        // Evita erro caso uma biblioteca tenha sido compilada com um Kotlin mais novo
        freeCompilerArgs.add("-Xskip-metadata-version-check")
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.09.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")

    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")

    // Vídeo do preview: RTSP pelo ExoPlayer (mesma versão do Media3 do app TF vMix Cut)
    implementation("androidx.media3:media3-exoplayer:1.8.0")
    implementation("androidx.media3:media3-exoplayer-rtsp:1.8.0")
}
