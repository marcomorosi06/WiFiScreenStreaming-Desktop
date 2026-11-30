import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    kotlin("jvm") version "2.4.20"
    id("org.jetbrains.compose") version "1.12.2"
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.20"
}

group = "com.cuscus.wifiscreenstreaming"
version = "0.1.0"

val appVersion = "1.0.0"

// Only the two public repositories, and Google's only for its own groups:
// no development feed, nothing a third party could publish a look-alike to.
// Every artifact is also checked against gradle/verification-metadata.xml
// once it exists (see BUILDING.md).
repositories {
    google {
        content {
            includeGroupByRegex("androidx\\..*")
            includeGroupByRegex("com\\.google\\..*")
            includeGroupByRegex("com\\.android\\..*")
        }
    }
    mavenCentral()
}

val osName = System.getProperty("os.name").lowercase()
val osArch = System.getProperty("os.arch").lowercase()
val isWindows = osName.contains("win")
val isMac = osName.contains("mac")
val isLinux = !isWindows && !isMac

val nativeOsDir = when {
    isWindows -> "windows"
    isMac -> "macos"
    else -> "linux"
}
val nativeArchDir = when {
    osArch.contains("aarch64") || osArch.contains("arm64") -> "arm64"
    else -> "x86_64"
}

// JavaCV 1.5.14 (August 2026) ships FFmpeg 8.1.2. The FFmpeg artifact is
// versioned as <ffmpeg>-<javacpp>; both numbers move together.
val javacvVersion = "1.5.14"
val ffmpegVersion = "8.1.2-$javacvVersion"
val coroutinesVersion = "1.10.2"

// The ffmpeg build from bytedeco comes in two flavours. The default one
// (LGPL) has the hardware encoders and OpenH264; -Pgpl=true takes the one
// with x264 and x265 as well, which makes the whole program GPL.
val gplFfmpeg = (findProperty("gpl") as String?)?.toBoolean() == true

// Linux runs only on Wayland, and only the JetBrains Runtime draws there.
// -PjbrHome=/path (or JBR_HOME) names it; it is also the runtime bundled
// into the Linux packages.
val jbrHome: String? = (findProperty("jbrHome") as String?) ?: System.getenv("JBR_HOME")

val targetPlatform = when {
    isWindows -> if (osArch.contains("64")) "windows-x86_64" else "windows-x86"
    isMac -> if (osArch.contains("aarch64") || osArch.contains("arm64")) "macosx-arm64" else "macosx-x86_64"
    else -> if (osArch.contains("aarch64") || osArch.contains("arm64")) "linux-arm64" else "linux-x86_64"
}

dependencies {
    implementation(compose.desktop.currentOs)
    // Material 3 is versioned on its own and Compose Multiplatform 1.12 has
    // no stable build of it yet: 1.12.0-alpha03 is the one JetBrains lists
    // for 1.12 (the stable 1.9 line does not run on foundation 1.12). It is
    // pinned exactly and checked by the verification metadata like the rest.
    implementation("org.jetbrains.compose.material3:material3:1.12.0-alpha03")
    // The Material icons of the interface (navigation, sections, buttons):
    // vector drawings compiled into classes, Apache-2.0, nothing loaded at run time.
    implementation("org.jetbrains.compose.material:material-icons-extended:1.7.3")

    implementation("org.bytedeco:javacv:$javacvVersion")
    implementation("org.bytedeco:ffmpeg:$ffmpegVersion:$targetPlatform" + if (gplFfmpeg) "-gpl" else "")
    implementation("org.bytedeco:javacpp:$javacvVersion:$targetPlatform")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:$coroutinesVersion")
    // Dispatchers.Main on the desktop is the Swing event thread, and only this
    // module provides it: the window and its state run there. Compose no
    // longer brings it along. Same version as the core module; the
    // coroutines BOM in its metadata keeps the two aligned.
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:$coroutinesVersion")
    implementation("org.jmdns:jmdns:3.5.9")
    implementation("org.bouncycastle:bcprov-jdk18on:1.87")
    // JmDNS logs through slf4j: the no-op binding makes sure nothing is logged anywhere.
    implementation("org.slf4j:slf4j-nop:2.0.17")
}

kotlin {
    jvmToolchain(21)
    compilerOptions {
        optIn.add("androidx.compose.material3.ExperimentalMaterial3Api")
        optIn.add("androidx.compose.foundation.ExperimentalFoundationApi")
        optIn.add("androidx.compose.ui.ExperimentalComposeUiApi")
    }
}

compose.desktop {
    application {
        mainClass = "MainKt"

        if (jbrHome != null) javaHome = jbrHome!!
        jvmArgs += hardenedJvmArgs()

        nativeDistributions {
            targetFormats(TargetFormat.Dmg, TargetFormat.Deb, TargetFormat.Rpm, TargetFormat.Msi)

            packageName = "WiFi Screen Streaming"
            packageVersion = appVersion

            // No java.instrument and no jdk.attach: nothing can load an agent into the running program.
            modules(
                "java.desktop",
                "java.management",
                "java.naming",
                "java.sql",
                "java.xml",
                "jdk.unsupported"
            )

            windows {
                iconFile.set(project.file("src/main/resources/app_icon.ico"))
                shortcut = true
                menu = true
                upgradeUuid = "6f2a4d5e-9b41-4c8f-8e2d-1a7c3b9f5d20"
            }

            macOS {
                iconFile.set(project.file("src/main/resources/app_icon.icns"))
                bundleID = "com.cuscus.wifiscreenstreaming"
            }

            linux {
                iconFile.set(project.file("src/main/resources/app_icon.png"))
                packageName = "wifi-screen-streaming"
                appCategory = "AudioVideo"
            }
        }
    }
}

/**
 * What the running program is told before anything starts. Every flag here
 * is about privacy or security; each one says why.
 */
fun hardenedJvmArgs(): List<String> {
    val args = mutableListOf(
        "-Djava.net.preferIPv6Addresses=false",
        // A crash must not leave the memory of the program on disk: that
        // memory holds pictures, sound and keys. No core dump, no heap
        // dump, and the crash report goes nowhere.
        "-XX:-CreateCoredumpOnCrash",
        "-XX:-HeapDumpOnOutOfMemoryError",
        "-XX:ErrorFile=" + if (isWindows) "NUL" else "/dev/null",
        // Other programs of the same user cannot attach to this one to read its memory.
        "-XX:+DisableAttachMechanism"
    )
    if (isLinux) {
        // Wayland only: the JetBrains Runtime's own toolkit, drawing on the CPU. Never X11.
        args += "-Dawt.toolkit.name=WLToolkit"
        args += "-Dskiko.renderApi=SOFTWARE"
        args += "--add-exports=java.desktop/sun.awt.wl=ALL-UNNAMED"
    }
    return args
}

/** On Linux the runtime that runs and is bundled must be able to draw on Wayland. */
val checkWaylandRuntime by tasks.registering {
    group = "verification"
    description = "Check that the Java runtime can draw on Wayland (Linux only)"
    doLast {
        if (!isLinux) return@doLast
        val home = jbrHome ?: System.getProperty("java.home")
        val toolkit = file("$home/lib/libawt_wlawt.so")
        if (!toolkit.isFile) {
            throw GradleException(
                "The runtime at $home cannot draw on Wayland, and this program never uses X11. " +
                    "Install the JetBrains Runtime 21 and pass -PjbrHome=/path/to/jbr (or set JBR_HOME)."
            )
        }
    }
}

tasks.matching { it.name == "run" || it.name.startsWith("package") || it.name.startsWith("createDistributable") }.configureEach {
    dependsOn(checkWaylandRuntime)
}

fun findCmake(): String {
    if (!isWindows) return "cmake"
    runCatching {
        val check = ProcessBuilder("cmake", "--version").redirectErrorStream(true).start()
        if (check.waitFor() == 0) return "cmake"
    }
    val candidates = mutableListOf<String>()
    val programFiles = listOf(
        System.getenv("ProgramFiles") ?: "C:\\Program Files",
        System.getenv("ProgramFiles(x86)") ?: "C:\\Program Files (x86)"
    )
    for (pf in programFiles) {
        for (year in listOf("2022", "2019", "2017")) {
            for (edition in listOf("Community", "Professional", "Enterprise", "BuildTools")) {
                candidates += "$pf\\Microsoft Visual Studio\\$year\\$edition\\Common7\\IDE\\CommonExtensions\\Microsoft\\CMake\\CMake\\bin\\cmake.exe"
            }
        }
    }
    val localAppData = System.getenv("LOCALAPPDATA") ?: ""
    if (localAppData.isNotEmpty()) {
        candidates += "$localAppData\\Programs\\CLion\\bin\\cmake\\win\\x64\\bin\\cmake.exe"
    }
    candidates += "C:\\Program Files\\CMake\\bin\\cmake.exe"
    val userProfile = System.getenv("USERPROFILE") ?: ""
    if (userProfile.isNotEmpty()) candidates += "$userProfile\\scoop\\shims\\cmake.exe"
    candidates += "C:\\ProgramData\\chocolatey\\bin\\cmake.exe"

    for (path in candidates) if (file(path).exists()) return path

    throw GradleException(
        "cmake not found. Install it with 'winget install Kitware.CMake' " +
        "or turn the internal audio off with --audio-external."
    )
}

val nativeSrcDir = file("src/main/native")
// One CMake folder per system and architecture: the same project folder can
// be built from Windows, Linux and macOS (dual boot, a shared disk) without
// one system's CMake cache getting in the way of another's.
val nativeBuildRoot = file("${layout.buildDirectory.get()}/native-build")
val nativeBuildDir = file("$nativeBuildRoot/$nativeOsDir-$nativeArchDir")
val nativeOutputDir = file("$nativeBuildDir/output")
val nativeResDir = file("src/main/resources/native/$nativeOsDir/$nativeArchDir")

/**
 * A CMake cache made for another source folder (the same project opened
 * from another system, or moved) makes CMake stop with an error. It holds
 * nothing worth keeping, so it is removed and CMake starts afresh.
 */
fun dropForeignCmakeCache(dir: File, source: File) {
    val cache = File(dir, "CMakeCache.txt")
    if (!cache.isFile) return
    val home = cache.readLines()
        .firstOrNull { it.startsWith("CMAKE_HOME_DIRECTORY:") }
        ?.substringAfter("=")
        ?.trim()
    // CMake keeps the path it was given, with forward slashes.
    val here = listOf(source.absolutePath, source.canonicalPath).map { it.replace("\\", "/") }
    val same = home != null && here.any { if (isWindows) it.equals(home, ignoreCase = true) else it == home }
    if (!same) {
        logger.lifecycle("CMake cache in ${dir.path} was made for ${home ?: "another folder"}: starting afresh")
        dir.deleteRecursively()
    }
}

val configureNative by tasks.registering(Exec::class) {
    group = "build"
    description = "Configure CMake for the native libraries (audio engine, Wayland capture, text input)"

    doFirst {
        // The single shared folder of earlier versions: its cache is of no use any more.
        File(nativeBuildRoot, "CMakeCache.txt").delete()
        File(nativeBuildRoot, "CMakeFiles").deleteRecursively()
        dropForeignCmakeCache(nativeBuildDir, nativeSrcDir)
        nativeBuildDir.mkdirs()
        nativeResDir.mkdirs()
    }

    val javaHome = System.getProperty("java.home")?.replace("\\", "/")
        ?: throw GradleException("java.home not found")

    workingDir = nativeBuildDir

    val args = mutableListOf(
        findCmake(),
        nativeSrcDir.absolutePath,
        "-DJAVA_HOME=$javaHome",
        "-DWFSS_REQUIRE_WAYLAND=" + if (isLinux) "ON" else "OFF",
        "-DCMAKE_BUILD_TYPE=Release"
    )
    args += if (isWindows) listOf("-G", "MinGW Makefiles") else listOf("-G", "Unix Makefiles")
    commandLine(args)
}

val buildNative by tasks.registering(Exec::class) {
    group = "build"
    description = "Build the native libraries"
    dependsOn(configureNative)
    workingDir = nativeBuildDir
    commandLine(findCmake(), "--build", ".", "--config", "Release", "--parallel")
}

val copyNativeLib by tasks.registering(Copy::class) {
    group = "build"
    description = "Copy the native libraries into the resources"
    dependsOn(buildNative)
    from(nativeOutputDir) {
        include("**/*.so", "**/*.dll", "**/*.dylib")
    }
    into(nativeResDir)
    eachFile { path = name }
    includeEmptyDirs = false
}

tasks.named("processResources") {
    dependsOn(copyNativeLib)
}

tasks.matching { it.name == "run" }.configureEach {
    if (this is JavaExec) standardInput = System.`in`
}

val checkCrypto by tasks.registering(JavaExec::class) {
    group = "verification"
    description = "Check the cryptographic layer of the input protocol"
    dependsOn("compileKotlin")
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("WssCryptoCheckKt")
}

val checkHandshake by tasks.registering(JavaExec::class) {
    group = "verification"
    description = "Check the handshake, pairing and remembered devices"
    dependsOn("compileKotlin")
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("WssHandshakeCheckKt")
}

val checkWfss by tasks.registering(JavaExec::class) {
    group = "verification"
    description = "Check WFSS v1: wire format, media keys, reassembly, congestion, adaptation, whole sessions over a lossy relay"
    dependsOn("compileKotlin")
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("WfssCheckKt")
}

tasks.named("check") {
    dependsOn(checkCrypto, checkHandshake, checkWfss)
}
