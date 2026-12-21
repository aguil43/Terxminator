plugins { alias(libs.plugins.android.library) }

android {
    namespace = "dev.terxminator.pty"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    ndkVersion = "28.2.13676358"
    defaultConfig {
        minSdk = 28
        ndk { abiFilters += "arm64-v8a" } // la app solo se publica para arm64
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    externalNativeBuild { ndkBuild { path = file("src/main/jni/Android.mk") } }
    testOptions.unitTests.all {
        it.dependsOn(hostLibrary)
        it.systemProperty("java.library.path", hostLibrary.get().temporaryDir.path)
    }
}

/** El mismo código C compilado para este equipo: los tests lo prueban con procesos de verdad. */
val hostLibrary = tasks.register<Exec>("buildHostPtyLibrary") {
    val source = file("src/main/jni/pty.c")
    val library = temporaryDir.resolve("libterxpty.so")
    val jdk = System.getProperty("java.home")
    inputs.file(source)
    inputs.property("jdk", jdk)
    outputs.file(library)
    commandLine(
        "cc", "-shared", "-fPIC", "-std=gnu11", "-Wall", "-Wextra", "-Werror",
        "-I$jdk/include", "-I$jdk/include/linux", "-o", library.path, source.path,
    )
}

dependencies {
    api(project(":core:session"))

    testImplementation(libs.junit)
}
