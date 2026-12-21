plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "dev.terxminator.app"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    defaultConfig {
        applicationId = "dev.terxminator.app"
        minSdk = 28
        // Con targetSdk 37 conectar a hosts de la LAN exige el permiso ACCESS_LOCAL_NETWORK:
        // subirlo implica pedir ese permiso en tiempo de ejecución.
        targetSdk = 36
        versionCode = 4
        versionName = "1.3.0"
    }
    buildFeatures { compose = true }
    testOptions.unitTests.isIncludeAndroidResources = true
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    packaging {
        resources.excludes += setOf(
            "META-INF/versions/9/OSGI-INF/MANIFEST.MF",
            "META-INF/{LICENSE,NOTICE,DEPENDENCIES}*",
        )
    }
}

dependencies {
    implementation(project(":core:session"))
    implementation(project(":core:pty"))
    implementation(project(":core:data"))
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
