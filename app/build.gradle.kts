import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

/**
 * Llave de firma de release, fuera del repositorio: por defecto ~/.config/terxminator/keystore.properties,
 * o la ruta de la propiedad terxminator.signing. Sin ella, el APK de release sale sin firmar (así en la CI).
 */
val signing: Properties? = providers.gradleProperty("terxminator.signing")
    .orElse(System.getProperty("user.home") + "/.config/terxminator/keystore.properties")
    .map { file(it) }.get()
    .takeIf { it.isFile }
    ?.let { file -> Properties().apply { file.inputStream().use(::load) } }

android {
    namespace = "dev.terxminator.app"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    defaultConfig {
        applicationId = "dev.terxminator.app"
        minSdk = 28
        // Con targetSdk 37 conectar a hosts de la LAN exige el permiso ACCESS_LOCAL_NETWORK:
        // subirlo implica pedir ese permiso en tiempo de ejecución.
        targetSdk = 36
        versionCode = 6
        versionName = "1.4.0"
        // Solo la arquitectura de la tablet (y de casi todas las actuales): el APK pesa mucho menos.
        ndk { abiFilters += "arm64-v8a" }
    }
    signingConfigs {
        if (signing != null) {
            create("release") {
                storeFile = file(signing.getProperty("storeFile"))
                storePassword = signing.getProperty("storePassword")
                keyAlias = signing.getProperty("keyAlias")
                keyPassword = signing.getProperty("keyPassword")
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
        }
    }
    buildFeatures { compose = true }
    testOptions.unitTests.isIncludeAndroidResources = true
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    packaging {
        // Los programas (Neovim) van como bibliotecas y hay que poder ejecutarlos: Android solo extrae a
        // nativeLibraryDir las bibliotecas comprimidas; las que van sin comprimir las carga del APK.
        jniLibs.useLegacyPackaging = true
        resources.excludes += setOf(
            "META-INF/versions/9/OSGI-INF/MANIFEST.MF",
            "META-INF/{LICENSE,NOTICE,DEPENDENCIES}*",
        )
    }
}

// NvimBinaryTest lee los binarios, el runtime y sus sumas, y AurxPilotTest el paquete piloto y sus fuentes:
// que Gradle repita los tests si cambian.
tasks.withType<Test>().configureEach {
    inputs.dir("src/main/assets/aurx")
    inputs.dir("../tools/aurx/piloto")
    inputs.dir("src/main/jniLibs")
    inputs.dir("src/main/assets/nvim")
    inputs.file("../tools/nvim/SHA256SUMS")
}

dependencies {
    implementation(project(":core:session"))
    implementation(project(":core:pty"))
    implementation(project(":core:data"))
    implementation(project(":core:aurx"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.activity.compose)
    implementation(libs.core.ktx)
    implementation(libs.documentfile)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.coroutines.android)
    implementation(libs.termlib)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric) // el proveedor de documentos y la interfaz
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    debugImplementation(libs.compose.ui.test.manifest) // Activity vacía para los tests de Compose; no va en release
    testImplementation(libs.mina.sshd.core)
    testImplementation(libs.mina.sshd.sftp)
}
