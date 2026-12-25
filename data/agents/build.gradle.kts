import org.gradle.api.tasks.Copy
import org.gradle.api.tasks.Exec

plugins {
    id("andy.data")
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
}

dependencies {
    add("desktopMainImplementation", project(":agent-store"))
}

val andyTerminalEngineCrate = rootProject.layout.projectDirectory.dir("native/andy-terminal-engine")
val andyTerminalEngineUniffiOut =
    layout.buildDirectory.dir("generated/andy-terminal-engine/uniffi")

fun andyTerminalEngineHostSlice(): Pair<String, String> {
    val os = System.getProperty("os.name").lowercase()
    val arch = System.getProperty("os.arch").lowercase()
    return when {
        os.contains("mac") || os.contains("darwin") -> {
            val slice = when (arch) {
                "aarch64", "arm64" -> "macos-arm64"
                "x86_64", "amd64" -> "macos-x86_64"
                else -> error("Unsupported macOS arch for andy-terminal-engine: $arch")
            }
            slice to "libandy_terminal_engine.dylib"
        }
        os.contains("linux") -> {
            val slice = when (arch) {
                "aarch64", "arm64" -> "linux-arm64"
                "x86_64", "amd64" -> "linux-x86_64"
                else -> error("Unsupported Linux arch for andy-terminal-engine: $arch")
            }
            slice to "libandy_terminal_engine.so"
        }
        os.contains("windows") -> {
            val slice = when (arch) {
                "aarch64", "arm64" -> "windows-arm64"
                "x86_64", "amd64" -> "windows-x86_64"
                else -> error("Unsupported Windows arch for andy-terminal-engine: $arch")
            }
            slice to "andy_terminal_engine.dll"
        }
        else -> error("Unsupported OS for andy-terminal-engine: $os")
    }
}

fun andyTerminalEngineCargoArtifactName(): String {
    val os = System.getProperty("os.name").lowercase()
    return when {
        os.contains("windows") -> "andy_terminal_engine.dll"
        os.contains("linux") -> "libandy_terminal_engine.so"
        else -> "libandy_terminal_engine.dylib"
    }
}

val isMacOsHost = System.getProperty("os.name").lowercase().let { it.contains("mac") || it.contains("darwin") }
val andyTerminalEngineHost = andyTerminalEngineHostSlice()
val andyTerminalEngineStaged = layout.buildDirectory.file(
    "native/andy-terminal-engine/${andyTerminalEngineHost.first}/${andyTerminalEngineHost.second}",
)
val andyTerminalEngineCargoTargetDir = providers.environmentVariable("CARGO_TARGET_DIR")
    .map { file(it) }
    .orElse(
        providers.environmentVariable("ANDY_CARGO_TARGET_ROOT")
            .map { file(it).resolve("andy-terminal-engine") },
    )
    .orElse(andyTerminalEngineCrate.dir("target").asFile)
    .get()

val buildAndyTerminalEngineNative by tasks.registering(Exec::class) {
    group = "build"
    description = "Builds the alacritty_terminal JNI/UniFFI native library via cargo for the host OS."
    workingDir = andyTerminalEngineCrate.asFile
    val (slice, _) = andyTerminalEngineHost
    val artifactName = andyTerminalEngineCargoArtifactName()
    environment("CARGO_TARGET_DIR", andyTerminalEngineCargoTargetDir.absolutePath)
    inputs.property("hostSlice", slice)
    inputs.property("cargoArtifactName", artifactName)
    // Only macOS runs generateAndyTerminalEngineUniffi; skip building uniffi/cli on Linux & Windows.
    inputs.property("includeUniffiCli", isMacOsHost)
    inputs.files(
        andyTerminalEngineCrate.file("Cargo.toml"),
        andyTerminalEngineCrate.file("Cargo.lock"),
        andyTerminalEngineCrate.file("uniffi-bindgen.rs"),
    ).withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.dir(andyTerminalEngineCrate.dir("src"))
        .withPathSensitivity(PathSensitivity.RELATIVE)
    outputs.file(andyTerminalEngineStaged)
    outputs.cacheIf { true }
    if (isMacOsHost) {
        commandLine("cargo", "build", "--release", "--features", "uniffi-cli")
    } else {
        commandLine("cargo", "build", "--release", "--lib")
    }
    val cargoOutFile = andyTerminalEngineCargoTargetDir.resolve("release/$artifactName")
    val stagedOut = andyTerminalEngineStaged
    doLast {
        check(cargoOutFile.isFile) { "cargo did not produce ${cargoOutFile.absolutePath}" }
        val dest = stagedOut.get().asFile
        dest.parentFile.mkdirs()
        cargoOutFile.copyTo(dest, overwrite = true)
    }
}

val generateAndyTerminalEngineUniffi by tasks.registering(Exec::class) {
    group = "build"
    description = "Generates UniFFI Kotlin bindings for the terminal-engine FFI probe."
    dependsOn(buildAndyTerminalEngineNative)
    workingDir = andyTerminalEngineCrate.asFile
    environment("CARGO_TARGET_DIR", andyTerminalEngineCargoTargetDir.absolutePath)
    val (slice, _) = andyTerminalEngineHost
    inputs.property("hostSlice", slice)
    inputs.file(andyTerminalEngineStaged).withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.files(
        andyTerminalEngineCrate.file("Cargo.toml"),
        andyTerminalEngineCrate.file("Cargo.lock"),
        andyTerminalEngineCrate.file("uniffi-bindgen.rs"),
    ).withPathSensitivity(PathSensitivity.RELATIVE)
    outputs.dir(andyTerminalEngineUniffiOut)
    outputs.cacheIf { true }
    onlyIf { isMacOsHost }
    val outDir = andyTerminalEngineUniffiOut
    doFirst {
        outDir.get().asFile.mkdirs()
    }
    commandLine(
        "cargo",
        "run",
        "--release",
        "--features",
        "uniffi-cli",
        "--bin",
        "uniffi-bindgen",
        "--",
        "generate",
        "--library",
        andyTerminalEngineStaged.get().asFile.absolutePath,
        "--language",
        "kotlin",
        "--out-dir",
        andyTerminalEngineUniffiOut.get().asFile.absolutePath,
        "--no-format",
    )
}

kotlin {
    sourceSets {
        desktopMain.dependencies {
            implementation(project(":core:platform"))
            implementation(project(":data:network"))
            implementation(project(":data:platform-tools"))
            implementation(project(":data:workspace"))
            implementation(project(":data:computer-use"))
            implementation(libs.mcp.kotlin.sdk)
            implementation(libs.acp)
            implementation(libs.pty4j)
            implementation(libs.ktor.server.core)
            implementation(libs.ktor.server.cio)
            implementation(libs.ktor.server.netty)
            implementation(libs.ktor.server.sse)
            implementation(libs.ktor.server.double.receive)
            implementation(libs.ktor.server.websockets)
            implementation(libs.ktor.server.compression)
            implementation(libs.web.push)
            implementation(libs.bouncycastle)
            implementation(libs.httpclient)
            implementation(libs.httpasyncclient)
            implementation(libs.tomlkt)
            implementation(libs.compose.runtime)
            implementation(libs.compose.foundation)
            implementation(libs.compose.ui)
        }
        desktopTest.dependencies {
            implementation(project(":agent-store"))
            implementation(project(":ui:core"))
            implementation(libs.compose.ui.test.junit4)
            implementation(compose.desktop.currentOs)
            implementation(libs.sqldelight.sqlite.driver)
            implementation(libs.ktor.client.cio)
            implementation(libs.ktor.client.websockets)
            implementation(libs.ktor.client.content.negotiation)
            implementation(libs.ktor.serialization.json)
            implementation(libs.jna)
            implementation(libs.jna.platform)
        }
        wasmJsMain.dependencies {
            implementation(libs.compose.runtime)
        }
        androidMain.dependencies {
            implementation(libs.compose.runtime)
        }
        val desktopTest by getting {
            if (System.getProperty("os.name").lowercase().contains("mac")) {
                kotlin.srcDir("src/desktopTestMacOs/kotlin")
                kotlin.srcDir(andyTerminalEngineUniffiOut)
            }
        }
    }
}

tasks.named("compileTestKotlinDesktop") {
    if (System.getProperty("os.name").lowercase().let { it.contains("mac") || it.contains("darwin") }) {
        dependsOn(generateAndyTerminalEngineUniffi)
    }
}

tasks.named<Copy>("desktopProcessResources") {
    dependsOn(buildAndyTerminalEngineNative)
    from(layout.buildDirectory.dir("native/andy-terminal-engine")) {
        include(
            "**/libandy_terminal_engine.dylib",
            "**/libandy_terminal_engine.so",
            "**/andy_terminal_engine.dll",
        )
        into("andy-terminal-engine")
    }
}

tasks.named("desktopTest") {
    dependsOn("desktopProcessResources")
}
