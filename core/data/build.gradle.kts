plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.ksp)
}

android {
    namespace = "dev.terxminator.data"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    defaultConfig { minSdk = 28 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

ksp { arg("room.schemaLocation", "$projectDir/schemas") }

dependencies {
    api(project(":core:ssh"))
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    implementation(libs.bouncycastle.prov) // scrypt de las copias de seguridad
    ksp(libs.room.compiler)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric) // Room necesita el SQLite de Android
}
