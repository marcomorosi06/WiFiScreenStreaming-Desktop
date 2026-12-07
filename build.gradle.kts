import java.util.zip.ZipFile
import java.security.MessageDigest
import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    kotlin("jvm") version "2.4.20"
    id("org.jetbrains.compose") version "1.12.2"
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.20"
}

group = "com.cuscus.wifiscreenstreaming"
version = "1.0.0"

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
    // QR codes of the pairing window: ZXing core (Apache-2.0, pure Java, no network).
    implementation("com.google.zxing:core:3.5.3")

    implementation("org.bytedeco:javacv:$javacvVersion")
    implementation("org.bytedeco:ffmpeg:$ffmpegVersion:$targetPlatform" + if (gplFfmpeg) "-gpl" else "")
    implementation("org.bytedeco:javacpp:$javacvVersion:$targetPlatform")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:$coroutinesVersion")
    // Dispatchers.Main on the desktop is the Swing event thread, and only this
    // module provides it: the window and its state run there. Compose no
    // longer brings it along. Same version as the core module; the
    // coroutines BOM in its metadata keeps the two aligned.
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:$coroutinesVersion")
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

        // The release build shrinks the jars with ProGuard: the rules keep the
        // classes bound by JNI and JavaCPP, and silence the optional
        // integrations of JavaCV that are not shipped (compose-desktop.pro).
        buildTypes.release.proguard {
            configurationFiles.from(project.file("compose-desktop.pro"))
        }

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

/*
 * The protocol: WFSS and WFSS-control on WFAS v3, from the bundle in wfss/
 * (specification and reference implementation), used unmodified. Every file
 * of the bundle is checked against wfss.sha256 before it is built: a
 * changed, missing or extra file stops the build. native/wfss-host drives
 * it and is built with cargo for this machine; the library goes into the
 * resources with the other native libraries.
 */
/**
 * Fails unless wfss/ is exactly the published bundle. A task class of its
 * own: it reads only its inputs, so it keeps working with the configuration
 * cache.
 */
abstract class CheckWfssBundle : DefaultTask() {
    @get:InputFile
    abstract val manifest: RegularFileProperty

    @get:InputDirectory
    abstract val bundle: DirectoryProperty

    @get:Input
    abstract val prefix: Property<String>

    @TaskAction
    fun check() {
        val root = bundle.get().asFile
        val expected = manifest.get().asFile.readLines().filter { it.isNotBlank() }.associate {
            it.substring(64).trimStart(' ', '*') to it.substring(0, 64)
        }
        val present = root.walkTopDown().filter { it.isFile }
            .map { prefix.get() + "/" + it.relativeTo(root).invariantSeparatorsPath }.toSet()
        val missing = expected.keys - present
        val extra = present - expected.keys
        if (missing.isNotEmpty() || extra.isNotEmpty()) {
            throw GradleException("wfss/ is not the published bundle: missing $missing, extra $extra")
        }
        for ((name, hash) in expected) {
            val f = File(root, name.removePrefix(prefix.get() + "/"))
            val md = MessageDigest.getInstance("SHA-256")
            f.inputStream().use { input ->
                val buf = ByteArray(65536)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    md.update(buf, 0, n)
                }
            }
            val got = md.digest().joinToString("") { b: Byte -> "%02x".format(b) }
            if (got != hash) throw GradleException("wfss/ is not the published bundle: $name changed")
        }
    }
}

val checkWfssBundle by tasks.registering(CheckWfssBundle::class) {
    group = "verification"
    description = "Check that the WFSS bundle in wfss/ is exactly the published one (wfss.sha256)"
    manifest.set(file("wfss.sha256"))
    bundle.set(file("wfss"))
    prefix.set("wfss")
}

/**
 * cargo: -Pcargo, $CARGO, the PATH, $CARGO_HOME/bin, ~/.cargo/bin. An IDE
 * started from the desktop does not read the shell profile that puts
 * ~/.cargo/bin on the PATH, so that place is looked at too. When nothing is
 * found the name is left as it is, and the build says so when it runs.
 */
fun findCargo(): String {
    (findProperty("cargo") as String?)?.takeIf { it.isNotBlank() }?.let { return it }
    val windows = System.getProperty("os.name").lowercase().contains("windows")
    val name = if (windows) "cargo.exe" else "cargo"
    val candidates = ArrayList<File>()
    System.getenv("CARGO")?.takeIf { it.isNotBlank() }?.let { candidates += File(it) }
    (System.getenv("PATH") ?: "").split(File.pathSeparatorChar).filter { it.isNotBlank() }
        .forEach { candidates += File(it, name) }
    System.getenv("CARGO_HOME")?.takeIf { it.isNotBlank() }?.let { candidates += File(it, "bin/$name") }
    candidates += File(System.getProperty("user.home"), ".cargo/bin/$name")
    return candidates.firstOrNull { it.isFile && it.canExecute() }?.absolutePath ?: "cargo"
}

val cargoHost = findCargo()

/** The message when cargo is nowhere: said before the build starts it, instead of "could not start 'cargo'". */
val cargoMissing: String? = if (File(cargoHost).isAbsolute || (findProperty("cargo") as String?)?.isNotBlank() == true) null else
    "cargo was not found, and the protocol library (native/wfss-host) is built with it.\n" +
        "Install Rust 1.97 or later with rustup (https://rustup.rs):\n" +
        "  curl --proto '=https' --tlsv1.2 -sSf https://sh.rustup.rs | sh\n" +
        "then open a new terminal (or stop the Gradle daemon: ./gradlew --stop), or point to cargo with -Pcargo=/path/to/cargo."
// rustc and the rustup proxies live next to cargo.
val cargoPath = File(cargoHost).parentFile?.absolutePath?.let { it + File.pathSeparator + (System.getenv("PATH") ?: "") }
    ?: (System.getenv("PATH") ?: "")
val hostDir = file("native/wfss-host")
val hostTarget = layout.buildDirectory.dir("wfss-host").get().asFile

val buildWfssHost by tasks.registering(Exec::class) {
    group = "build"
    description = "Build native/wfss-host (the protocol) with cargo"
    dependsOn(checkWfssBundle)
    inputs.dir("native/wfss-host/src")
    inputs.file("native/wfss-host/Cargo.toml")
    inputs.file("native/wfss-host/Cargo.lock")
    inputs.dir("wfss/crates")
    outputs.dir(hostTarget)
    workingDir = hostDir
    environment("CARGO_TARGET_DIR", hostTarget.absolutePath)
    doFirst { cargoMissing?.let { throw GradleException(it) } }
    environment("PATH", cargoPath)
    // Reproducible: the folders of the sources and of cargo are written as /src
    // and /cargo in the library (Rust: --remap-path-prefix; the C of WFAS v3:
    // -ffile-prefix-map, through a small cc wrapper, as its build.rs calls $TARGET_CC
    // with fixed options); Windows' linker writes no time stamp; macOS' ar no dates.
    val repo = rootDir.canonicalPath
    val cargoHome = (System.getenv("CARGO_HOME")?.takeIf { it.isNotBlank() }?.let { File(it) }
        ?: File(System.getProperty("user.home"), ".cargo")).canonicalPath
    val ccWrapper = File(hostTarget, if (isWindows) "wfss-cc/cc.cmd" else "wfss-cc/cc")
    environment(
        "RUSTFLAGS",
        "--remap-path-prefix=$repo=/src --remap-path-prefix=$cargoHome=/cargo" +
            if (isWindows) " -C link-arg=-Wl,--no-insert-timestamp" else ""
    )
    environment("TARGET_CC", ccWrapper.absolutePath)
    environment("ZERO_AR_DATE", "1")
    doFirst {
        ccWrapper.parentFile.mkdirs()
        if (isWindows) {
            ccWrapper.writeText("@echo off\r\ncc \"-ffile-prefix-map=$repo=/src\" %*\r\n")
        } else {
            ccWrapper.writeText("#!/bin/sh\nexec cc '-ffile-prefix-map=" + repo.replace("'", "'\\''") + "=/src' \"\$@\"\n")
            ccWrapper.setExecutable(true, true)
        }
    }
    // Windows: the GNU toolchain, whose cc and ar build WFAS v3 as its build.rs expects.
    commandLine(cargoHost, "build", "--release", "--locked")
}

val copyWfssHost by tasks.registering(Copy::class) {
    group = "build"
    description = "Copy the protocol library into the resources"
    dependsOn(buildWfssHost)
    from(File(hostTarget, "release")) {
        include("libwfss_host.so", "libwfss_host.dylib", "wfss_host.dll")
    }
    into(nativeResDir)
}

tasks.named("processResources") {
    dependsOn(copyWfssHost)
}

val checkWfssHost by tasks.registering(Exec::class) {
    group = "verification"
    description = "Unit tests of native/wfss-host (the end-to-end test needs network namespaces: tools/netns_setup.py)"
    dependsOn(checkWfssBundle)
    workingDir = hostDir
    environment("CARGO_TARGET_DIR", hostTarget.absolutePath)
    doFirst { cargoMissing?.let { throw GradleException(it) } }
    environment("PATH", cargoPath)
    commandLine(cargoHost, "test", "--locked")
}

tasks.named("check") {
    dependsOn(checkWfssBundle, checkWfssHost)
}

// ---------------------------------------------------------------------------
// Licences. Every licence text copied from another project is pinned in
// scripts/licence-copies.lock (commit and SHA-256 of the text, line endings
// made LF); verifyLicenceCopies checks the copies on every build, and that
// every file of src/main/resources/licenses is listed in its README.txt and
// files.txt. scripts/check-licence-copies.py does the same and, with
// --online, reads each text upstream again (the release workflow runs it).

abstract class VerifyLicenceCopies : DefaultTask() {
    @get:InputFile
    abstract val lock: RegularFileProperty

    @get:InputDirectory
    abstract val folder: DirectoryProperty

    @get:Internal
    abstract val root: DirectoryProperty

    @TaskAction
    fun verify() {
        val base = folder.get().asFile
        val top = root.get().asFile
        fun lfSha(b: ByteArray): String {
            val t = String(b, Charsets.ISO_8859_1).replace("\r\n", "\n").replace("\r", "\n")
            return MessageDigest.getInstance("SHA-256").digest(t.toByteArray(Charsets.ISO_8859_1))
                .joinToString("") { x: Byte -> "%02x".format(x) }
        }
        val problems = mutableListOf<String>()
        val locked = mutableSetOf<String>()
        val pending = mutableListOf<String>()
        lock.get().asFile.readLines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.forEach { line ->
            val f = line.split(Regex("\\s+"))
            if (f.size != 6) {
                problems += "licence-copies.lock: a line needs 6 fields: $line"
                return@forEach
            }
            val rel = f[5].substringAfter("resources/licenses/")
            locked += rel
            if (f[2] == "-" || f[4] == "-") {
                pending += f[0]
                return@forEach
            }
            val copy = File(base, rel)
            if (!copy.isFile) problems += "${f[0]}: licenses/$rel is missing"
            else if (lfSha(copy.readBytes()) != f[4]) problems += "${f[0]}: licenses/$rel is not the upstream ${f[3]} the lock pins"
        }
        val own = mapOf(
            "wifi-screen-streaming/LICENSE.txt" to "LICENSE.md",
            "WFSS-MIT.txt" to "wfss/LICENSE",
            "WFSS-THIRD-PARTY.txt" to "wfss/THIRD_PARTY_NOTICES.md"
        )
        for ((rel, original) in own) {
            val a = File(base, rel)
            val b = File(top, original)
            if (!a.isFile || !b.isFile || lfSha(a.readBytes()) != lfSha(b.readBytes())) problems += "licenses/$rel is not $original"
        }
        val written = setOf("README.txt", "files.txt", "wifi-screen-streaming/NOTICE.txt")
        val onDisk = base.walkTopDown().filter { it.isFile }.map { it.relativeTo(base).invariantSeparatorsPath }.toSet()
        val listed = File(base, "files.txt").readLines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.toSet()
        val readme = File(base, "README.txt").readText()
        (onDisk - listed).forEach { problems += "licenses/$it is not in licenses/files.txt" }
        (listed - onDisk).forEach { problems += "licenses/files.txt lists $it, which is not there" }
        onDisk.filter { it !in setOf("README.txt", "files.txt") && it !in readme }.forEach { problems += "licenses/$it is not named in licenses/README.txt" }
        onDisk.filter { it !in locked && it !in own && it !in written }.forEach { problems += "licenses/$it is neither pinned nor one of the program's own files" }
        if (pending.isNotEmpty()) {
            logger.warn("Licence texts not pinned yet (a release is refused until they are): $pending. " +
                "Run scripts/check-licence-copies.py --fetch NAME --commit COMMIT.")
        }
        if (problems.isNotEmpty()) throw GradleException("Licence texts:\n  " + problems.joinToString("\n  "))
    }
}

val verifyLicenceCopies by tasks.registering(VerifyLicenceCopies::class) {
    group = "verification"
    description = "Check the licence texts against scripts/licence-copies.lock, README.txt and files.txt"
    lock.set(file("scripts/licence-copies.lock"))
    folder.set(file("src/main/resources/licenses"))
    root.set(layout.projectDirectory)
}

tasks.named("processResources") { dependsOn(verifyLicenceCopies) }

// ---------------------------------------------------------------------------
// The licence inventory: every jar the packages carry (runtimeClasspath, with
// its exact version) and every native file inside the jars of JavaCPP, each
// with the licence texts that cover it, in licence-inventory.lock. A package
// is refused when it would carry something the inventory does not name, or
// names with a text that is not in src/main/resources/licenses.
//
// -PwriteLicenceInventory=true adds what this platform resolves to the file
// (entries of other platforms are kept; licences are guessed from the group
// and file names below, and UNKNOWN where no rule fits): read it, fix every
// UNKNOWN by hand (and add the text it needs), and commit it. Run it on each
// platform you package on.

val inventoryGuesses: List<Pair<Regex, String>> = listOf(
    // Native files inside the JavaCPP jars, by name: these come first, as their
    // ids start with the id of the jar that holds them.
    Regex("!/.*/(lib)?jnijavacpp[^/]*$") to "javacpp/LICENSE.txt",
    Regex("!/.*/(lib)?jni[^/]*$") to "javacpp-presets/LICENSE.txt",
    Regex("!/.*/(lib)?(avcodec|avdevice|avfilter|avformat|avutil|postproc|swresample|swscale)[^/]*$") to
        "ffmpeg/LICENSE.md,ffmpeg/COPYING.LGPLv3,ffmpeg/COPYING.GPLv3",
    Regex("!/.*/(lib)?(ssl|crypto)[-.][^/]*$") to "ffmpeg-libraries/openssl.txt",
    Regex("!/.*/libasound[^/]*$") to "ffmpeg-libraries/alsa-lib.txt",
    Regex("!/.*/libva[^/]*$") to "ffmpeg-libraries/libva.txt",
    Regex("!/.*/libdrm[^/]*$") to "ffmpeg-libraries/libdrm.txt",
    Regex("!/.*/(libstdc\\+\\+|libgcc_s)[^/]*$") to "gcc/COPYING.RUNTIME.txt,gcc/COPYING3.txt",
    // Any other native file: a person reads it.
    Regex("!/") to "UNKNOWN",
    Regex("^org\\.jetbrains\\.kotlinx:kotlinx-coroutines") to "kotlinx-coroutines/LICENSE.txt",
    Regex("^org\\.jetbrains\\.kotlin:") to "kotlin/LICENSE.txt,kotlin/NOTICE.txt",
    Regex("^org\\.jetbrains\\.skiko:") to "Apache-2.0.txt,skia/LICENSE.txt",
    Regex("^(org\\.jetbrains\\.compose|org\\.jetbrains\\.androidx|androidx|org\\.jetbrains\\.kotlinx|org\\.jetbrains\\.runtime|org\\.jspecify)[.:]") to "Apache-2.0.txt",
    Regex("^org\\.jetbrains:annotations:") to "Apache-2.0.txt",
    Regex("^com\\.google\\.zxing:") to "zxing/LICENSE.txt",
    Regex("^org\\.bytedeco:javacpp:") to "javacpp/LICENSE.txt",
    Regex("^org\\.bytedeco:javacv:") to "javacv/LICENSE.txt",
    Regex("^org\\.bytedeco:ffmpeg:") to "javacpp-presets/LICENSE.txt,ffmpeg/LICENSE.md,ffmpeg/COPYING.LGPLv3,ffmpeg/COPYING.GPLv3",
    Regex("^org\\.bytedeco:") to "javacpp-presets/LICENSE.txt",
)

abstract class LicenceInventory : DefaultTask() {
    @get:Internal
    abstract val inventory: RegularFileProperty

    @get:Internal
    abstract val licences: DirectoryProperty

    @get:Input
    abstract val write: Property<Boolean>

    @get:Internal
    abstract val artifacts: ListProperty<Pair<String, File>>

    @get:Internal
    abstract val guesses: ListProperty<Pair<Regex, String>>

    @TaskAction
    fun run() {
        val nativeName = Regex(".*\\.(so(\\.[0-9.]+)?|dll|dylib)$")
        val current = linkedMapOf<String, String>()
        for ((id, file) in artifacts.get()) {
            current[id] = ""
            if (id.startsWith("org.bytedeco:") && id.count { it == ':' } >= 3) {
                ZipFile(file).use { zip ->
                    zip.entries().asSequence().filter { !it.isDirectory && nativeName.matches(it.name) }
                        .forEach { current["$id!/${it.name}"] = "" }
                }
            }
        }
        val lockFile = inventory.get().asFile
        val known = linkedMapOf<String, String>()
        if (lockFile.isFile) {
            lockFile.readLines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.forEach {
                val parts = it.split(Regex("\\s+"), limit = 2)
                known[parts[0]] = parts.getOrElse(1) { "UNKNOWN" }
            }
        }
        if (write.get()) {
            for (id in current.keys) {
                if (id !in known) known[id] = guesses.get().firstOrNull { it.first.containsMatchIn(id) }?.second ?: "UNKNOWN"
            }
            lockFile.writeText(
                "# The licence inventory of the packages (build.gradle.kts, checkLicenceInventory):\n" +
                    "# each jar and each native file inside a JavaCPP jar, with the texts in\n" +
                    "# src/main/resources/licenses that cover it. Made with -PwriteLicenceInventory=true\n" +
                    "# on each platform, read and corrected by hand: no line may say UNKNOWN.\n" +
                    known.entries.sortedBy { it.key }.joinToString("") { "${it.key} ${it.value}\n" }
            )
            logger.lifecycle("Wrote ${lockFile.name}: read it, fix every UNKNOWN, then commit it.")
            return
        }
        if (!lockFile.isFile) {
            throw GradleException("licence-inventory.lock is missing: make it with -PwriteLicenceInventory=true, read it and commit it")
        }
        val problems = mutableListOf<String>()
        val base = licences.get().asFile
        for (id in current.keys) {
            val lic = known[id]
            when {
                lic == null -> problems += "$id is not in licence-inventory.lock"
                lic == "UNKNOWN" -> problems += "$id has no licence in licence-inventory.lock"
                else -> lic.split(',').map { it.trim() }.filter { !File(base, it).isFile }
                    .forEach { problems += "$id: licenses/$it is missing" }
            }
        }
        if (problems.isNotEmpty()) throw GradleException("Licence inventory:\n  " + problems.joinToString("\n  "))
        logger.lifecycle("Licence inventory: ${current.size} entries, each covered.")
    }
}

val checkLicenceInventory by tasks.registering(LicenceInventory::class) {
    group = "verification"
    description = "Check every shipped jar and native file against licence-inventory.lock (-PwriteLicenceInventory=true to add)"
    inventory.set(file("licence-inventory.lock"))
    licences.set(file("src/main/resources/licenses"))
    write.set((findProperty("writeLicenceInventory") as String?)?.toBoolean() == true)
    guesses.set(inventoryGuesses)
    outputs.upToDateWhen { false }
    artifacts.set(provider {
        configurations.getByName("runtimeClasspath").resolvedConfiguration.resolvedArtifacts.map { a ->
            val v = a.moduleVersion.id
            val id = "${v.group}:${v.name}:${v.version}" + (a.classifier?.let { ":$it" } ?: "")
            id to a.file
        }
    })
}

tasks.matching {
    it.name.startsWith("package") || it.name.startsWith("createDistributable") || it.name.startsWith("createReleaseDistributable")
}.configureEach { dependsOn(checkLicenceInventory, verifyLicenceCopies) }

// ---------------------------------------------------------------------------
// Reproducible builds: archives without file times and in a fixed order, so the
// same tag gives the same jars anywhere (the release workflow builds every
// package twice and compares them).
tasks.withType<AbstractArchiveTask>().configureEach {
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}
