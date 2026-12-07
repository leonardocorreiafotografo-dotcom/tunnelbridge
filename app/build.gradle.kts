plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.tunnelnet"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.tunnelnet"
        minSdk = 26          // Android 8.0
        targetSdk = 34
        versionCode = 30
        versionName = "7.0.0"
    }

    signingConfigs {
        create("fixa") {
            storeFile = file("tunnelbridge.jks")
            storePassword = "tunnelbridge"
            keyAlias = "tunnelbridge"
            keyPassword = "tunnelbridge"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("fixa")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            isDebuggable = false
            isJniDebuggable = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Chave fixa: novas versões instalam por cima da anterior
            signingConfig = signingConfigs.getByName("fixa")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
    }
    packaging {
        jniLibs { useLegacyPackaging = true }
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.09.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.core:core-ktx:1.13.1")

    // QR Code: geração (core) + leitura pela câmera (embedded)
    implementation("com.google.zxing:core:3.5.3")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")

    // Faixa de anúncio (Google AdMob)
    implementation("com.google.android.gms:play-services-ads:23.6.0")


    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
