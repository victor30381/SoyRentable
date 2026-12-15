import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// ---------------------------------------------------------------------------
// Firma estable
//
// Android sólo instala un APK encima del que ya está instalado si ambos están
// firmados con la MISMA clave. Si la clave cambia, el instalador responde
// "Aplicación no instalada". Por eso la firma ya no puede ser la clave debug
// que genera cada corrida de CI: tiene que ser siempre ésta.
//
// La clave NO vive en el repo (el repo es público). Se arma así:
//   - CI (GitHub Actions): secret KEYSTORE_BASE64   -> keystore/soyrentable.p12
//                          secret KEYSTORE_PASSWORD -> SOYRENTABLE_KEYSTORE_PASSWORD
//   - Local: keystore/soyrentable.p12 + en local.properties la línea
//            soyrentable.keystore.password=...
// ---------------------------------------------------------------------------
val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

val stableKeystore = rootProject.file("keystore/soyrentable.p12")
val stablePassword = System.getenv("SOYRENTABLE_KEYSTORE_PASSWORD")
    ?: localProps.getProperty("soyrentable.keystore.password")
    ?: ""
val stableAlias = System.getenv("SOYRENTABLE_KEY_ALIAS")
    ?: localProps.getProperty("soyrentable.key.alias")
    ?: "soyrentable"
val hasStableKey = stableKeystore.isFile && stableKeystore.length() > 0 && stablePassword.isNotBlank()

android {
    namespace = "com.personal.rentabilidad"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.personal.rentabilidad"
        minSdk = 26
        targetSdk = 34

        // La última versión pública (1.8.6) tiene versionCode 28.
        // Mantener la numeración de Actions cuando sea superior a este piso.
        versionCode = maxOf(29, System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull()?.plus(1) ?: 0)
        versionName = "1.9.4"
    }

    signingConfigs {
        if (hasStableKey) {
            create("stable") {
                storeFile = stableKeystore
                storeType = "PKCS12"
                storePassword = stablePassword
                keyAlias = stableAlias
                keyPassword = stablePassword
            }
        }
    }

    buildTypes {
        getByName("debug") {
            isMinifyEnabled = false
            applicationIdSuffix = ".prueba190ocr"
            versionNameSuffix = "-ocr"
            if (hasStableKey) signingConfig = signingConfigs.getByName("stable")
        }
        getByName("release") {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            if (hasStableKey) signingConfig = signingConfigs.getByName("stable")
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

if (!hasStableKey) {
    logger.warn(
        "AVISO: falta la clave de firma estable (keystore/soyrentable.p12 + " +
        "SOYRENTABLE_KEYSTORE_PASSWORD). El APK se firmará con la clave debug " +
        "autogenerada y NO podrá instalarse como actualización."
    )
}

dependencies {
    implementation("com.google.mlkit:text-recognition:16.0.1")
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.appcompat:appcompat:1.6.1")
}
