import javax.inject.Inject

plugins { alias(libs.plugins.android.library) }

android {
    namespace = "dev.terxminator.aurx"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    ndkVersion = "28.2.13676358"
    defaultConfig { minSdk = 28 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions.unitTests.all {
        it.dependsOn(hostClient)
        it.systemProperty("aurx.client", hostClient.get().temporaryDir.resolve("aurx").path)
    }
}

/**
 * El cliente `aurx` es un ejecutable, no una biblioteca, y la compilación nativa de Android solo empaqueta
 * bibliotecas: se compila con el clang del NDK y se entrega como `libaurx.so`, que Android extrae a
 * nativeLibraryDir y deja ejecutar.
 */
abstract class BuildAurxClient @Inject constructor(private val exec: ExecOperations) : DefaultTask() {
    @get:InputFile abstract val source: RegularFileProperty
    @get:Input abstract val ndk: Property<String>
    @get:OutputDirectory abstract val output: DirectoryProperty

    @TaskAction
    fun build() {
        val host = if (System.getProperty("os.name").startsWith("Mac")) "darwin-x86_64" else "linux-x86_64"
        val library = output.get().file("arm64-v8a/libaurx.so").asFile
        library.parentFile.mkdirs()
        exec.exec {
            commandLine(
                "${ndk.get()}/toolchains/llvm/prebuilt/$host/bin/clang", "--target=aarch64-linux-android28",
                "-std=c11", "-Wall", "-Wextra", "-Werror", "-O2", "-fPIE", "-pie", "-s",
                "-Wl,-z,max-page-size=16384", "-o", library.path, source.get().asFile.path,
            )
        }
    }
}

androidComponents {
    onVariants { variant ->
        val name = variant.name.replaceFirstChar { it.uppercase() }
        val task = tasks.register<BuildAurxClient>("build${name}AurxClient") {
            source.set(layout.projectDirectory.file("src/main/c/aurx.c"))
            ndk.set(sdkComponents.ndkDirectory.map { it.asFile.path })
        }
        variant.sources.jniLibs?.addGeneratedSourceDirectory(task, BuildAurxClient::output)
    }
}

/** El mismo cliente compilado para este equipo: los tests lo ejecutan contra un servidor de prueba. */
val hostClient = tasks.register<Exec>("buildHostAurxClient") {
    val source = file("src/main/c/aurx.c")
    val binary = temporaryDir.resolve("aurx")
    inputs.file(source)
    outputs.file(binary)
    commandLine("cc", "-std=c11", "-Wall", "-Wextra", "-Werror", "-DAURX_SHELL=\"/bin/sh\"",
        "-DAURX_LINKER=\"/bin/echo\"", "-o", binary.path, source.path)
}

dependencies {
    implementation(project(":core:session")) // HomePaths: el confinamiento a ~
    implementation(libs.bouncycastle.prov) // Ed25519: minSdk 28 no lo trae

    testImplementation(libs.junit)
    testImplementation(libs.robolectric) // org.json de verdad
}
