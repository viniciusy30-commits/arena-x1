plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val run = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()

android {
    namespace = "com.arenax1.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.arenax1.app"
        minSdk = 24
        targetSdk = 34
        versionCode = run
        versionName = "1.$run"
    }

    signingConfigs {
        getByName("debug") {
            storeFile = file("arenax1.keystore")
            storePassword = "arenax1pass"
            keyAlias = "arenax1"
            keyPassword = "arenax1pass"
        }
    }

    buildTypes {
        getByName("debug") {
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    buildFeatures { buildConfig = true }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    // Compila só o código do jogo. Restos de projetos antigos em src/main/java são ignorados.
    sourceSets {
        getByName("main") {
            java.setSrcDirs(listOf("src/game/java"))
            kotlin.setSrcDirs(listOf("src/game/java"))
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
}
