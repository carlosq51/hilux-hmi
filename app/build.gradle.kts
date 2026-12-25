import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// Llave de firma del proyecto (no se sube a GitHub). Sin ella se usa la llave debug.
val keystoreProps = Properties().apply {
    rootProject.file("keystore/keystore.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}

android {
    namespace = "pe.hilux.hmi"
    compileSdk = 35

    defaultConfig {
        applicationId = "pe.hilux.hmi"
        // El radio es Android 11 (verificado por ADB); minSdk 24 deja margen para otros radios.
        minSdk = 24
        targetSdk = 34
        versionCode = providers.gradleProperty("hmi.versionCode").get().toInt()
        versionName = providers.gradleProperty("hmi.versionName").get()
        buildConfigField("String", "UPDATE_REPO", "\"${providers.gradleProperty("hmi.updateRepo").get()}\"")
    }

    signingConfigs {
        if (keystoreProps.isNotEmpty()) create("hilux") {
            storeFile = rootProject.file("keystore/" + keystoreProps.getProperty("storeFile"))
            storePassword = keystoreProps.getProperty("storePassword")
            keyAlias = keystoreProps.getProperty("keyAlias")
            keyPassword = keystoreProps.getProperty("keyPassword")
        }
    }

    buildTypes {
        val signing = signingConfigs.findByName("hilux") ?: signingConfigs.getByName("debug")
        debug { signingConfig = signing }
        release {
            // R8 desactivado por ahora: Filament usa JNI y reflexión; se activa cuando haya pruebas.
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signing
        }
    }
    lint {
        checkReleaseBuilds = false   // ahorra memoria y descargas al publicar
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
}

dependencies {
    implementation(project(":updater"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.animation)
    implementation(libs.androidx.icons.extended)

    // Motor 3D: modelo glTF de la Hilux exportado desde Blender
    implementation(libs.filament.android)
    implementation(libs.filament.gltfio)
    implementation(libs.filament.utils)

    debugImplementation(libs.androidx.ui.tooling)
}
