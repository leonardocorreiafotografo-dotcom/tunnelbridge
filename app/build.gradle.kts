import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Assinatura de release: lê de variáveis de ambiente (CI/GitHub Secrets) ou de keystore.properties
// (fora do Git). Se nada estiver configurado, cai na chave de desenvolvimento comitada, para o
// build de CI continuar funcionando. A senha NUNCA fica no código nem é comitada.
val ksProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
fun cfg(env: String, key: String): String? =
    (System.getenv(env) ?: ksProps.getProperty(key))?.takeIf { it.isNotBlank() }
val relStoreFile = cfg("TUNNELNET_STORE_FILE", "storeFile")
val relStorePass = cfg("TUNNELNET_STORE_PASSWORD", "storePassword")
val relKeyAlias = cfg("TUNNELNET_KEY_ALIAS", "keyAlias")
val relKeyPass = cfg("TUNNELNET_KEY_PASSWORD", "keyPassword")
val hasRelease = relStoreFile != null && relStorePass != null && relKeyAlias != null && relKeyPass != null

android {
    namespace = "com.tunnelnet"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.tunnelnet"
        minSdk = 26          // Android 8.0
        targetSdk = 34
        versionCode = 42
        versionName = "7.3.2"
    }

    signingConfigs {
        // Chave de desenvolvimento (comitada) — usada quando não há chave de release configurada.
        create("dev") {
            storeFile = file("tunnelbridge.jks")
            storePassword = "tunnelbridge"
            keyAlias = "tunnelbridge"
            keyPassword = "tunnelbridge"
        }
        if (hasRelease) {
            create("release") {
                storeFile = file(relStoreFile!!)
                storePassword = relStorePass
                keyAlias = relKeyAlias
                keyPassword = relKeyPass
            }
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("dev")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            isDebuggable = false
            isJniDebuggable = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Chave fixa: novas versões instalam por cima da anterior.
            signingConfig = signingConfigs.getByName(if (hasRelease) "release" else "dev")
            vcsInfo { include = false }
        }
    }

    // Não embute informações de dependências (lista legível) no APK/bundle.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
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
        buildConfig = true
    }
    packaging {
        jniLibs { useLegacyPackaging = true }
        resources {
            // Remove metadados de build/depuração que revelam o ambiente de compilação.
            excludes += setOf(
                "META-INF/version-control-info.textproto",
                "META-INF/com/android/build/gradle/app-metadata.properties",
                "META-INF/*.version",
                "META-INF/*.kotlin_module",
                "DebugProbesKt.bin",
                "kotlin-tooling-metadata.json",
            )
        }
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
