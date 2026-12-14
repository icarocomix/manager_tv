plugins {
    id("com.android.application")
}

android {
    namespace = "com.icarocomix.icaromanagertv.mobile"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.icarocomix.icaromanagertv.mobile"
        minSdk = 26
        targetSdk = 36
        // Versione comune alle due app, letta da version.properties nel build.gradle.kts radice.
        versionCode = rootProject.extra["appVersionCode"] as Int
        versionName = rootProject.extra["appVersionName"] as String
        // libVLC porta librerie native: solo le architetture ARM di TV e telefoni reali, per
        // contenere la dimensione dell'APK (le x86 servono solo agli emulatori).
        ndk {
            abiFilters += listOf("armeabi-v7a", "arm64-v8a")
        }
    }

    // Librerie native di libVLC compresse nell'APK ed estratte all'installazione: l'APK pesa
    // circa la metà rispetto alle librerie non compresse (allineate per il caricamento diretto).
    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // App per uso personale installata a mano: firmo la release con la chiave di debug locale.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // Test JVM della logica di instradamento: le chiamate a android.util.Log restituiscono il
    // valore predefinito invece di lanciare "Method not mocked".
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation(project(":common"))
    implementation("androidx.activity:activity-ktx:1.13.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.10.0")
    // Client WebSocket con ping periodici: rileva in pochi secondi un collegamento caduto.
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // Visione sul telefono (v1.14): stesso Media3 della TV, solo player e interfaccia. Il flusso
    // HTTP progressivo dal disco della TV non richiede i moduli DASH/HLS.
    implementation("androidx.media3:media3-exoplayer:1.10.0")
    implementation("androidx.media3:media3-ui:1.10.0")

    testImplementation("junit:junit:4.13.2")
}
