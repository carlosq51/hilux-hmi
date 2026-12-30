import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// Misma llave que la app del radio (ver app/build.gradle.kts).
val keystoreProps = Properties().apply {
    rootProject.file("keystore/keystore.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}

android {
    namespace = "pe.hilux.link"
    compileSdk = 35

    defaultConfig {
        applicationId = "pe.hilux.link"
        minSdk = 26
        targetSdk = 34
        versionCode = providers.gradleProperty("hmi.versionCode").get().toInt()
        versionName = providers.gradleProperty("hmi.versionName").get()
        buildConfigField("String", "UPDATE_REPO", "\"${providers.gradleProperty("hmi.updateRepo").get()}\"")
        // Solo ARM (el radio y los celulares). Para el emulador del PC: ./gradlew ... -Pemulator (agrega x86).
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
            if (project.hasProperty("emulator")) abiFilters += listOf("x86", "x86_64")
        }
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
            // R8, como la app del radio: el código baja de ~10 MB a unos pocos
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signing
        }
    }
    // La vista previa del radio en el celular no necesita los videos del modo cine (5 MB): sin ellos usa el 3D.
    androidResources {
        ignoreAssetsPattern = "!<dir>cine"
    }
    lint {
        checkReleaseBuilds = false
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
    implementation(project(":hmi"))   // interfaz del radio para la vista previa (incluye :updater)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.material3)
}
