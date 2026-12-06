/*
 * Copyright (c) 2026 Marco Morosi
 *
 * Licensed under the EUPL, Version 1.2 or - as soon they will be approved by
 * the European Commission - subsequent versions of the EUPL (the "Licence");
 * You may not use this work except in compliance with the Licence.
 * You may obtain a copy of the Licence at:
 *
 * https://joinup.ec.europa.eu/software/page/eupl
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the Licence is distributed on an "AS IS" basis,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the Licence for the specific language governing permissions and
 * limitations under the Licence.
 */
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions

/**
 * The native libraries packed inside the program. A library has to be a
 * file before the system can load it, so each one is copied out first:
 *  - into a place only this user can write, with a name nobody can guess;
 *  - on Linux into the user's runtime folder, which lives in memory, so
 *    not even the program's own code touches the disk;
 *  - removed as soon as it is loaded wherever the system allows it. Windows
 *    keeps a loaded library locked: those copies are removed at the next
 *    start, once nobody holds them.
 */
object NativeLibrary {

    private const val PREFIX = "wfss-native-"

    private val loaded = HashMap<String, String?>()

    /** Where the copy of a loaded library lives (Windows keeps it while loaded; elsewhere it is gone). */
    private val paths = HashMap<String, String>()

    /** The file of a loaded library, while it is there (Windows): for rundll32 (WindowsLayout). */
    @Synchronized
    fun pathOf(name: String): String? = paths[name]?.takeIf { File(it).isFile }

    val os: String = System.getProperty("os.name", "").lowercase().let {
        when {
            it.contains("win") -> "windows"
            it.contains("mac") -> "macos"
            else -> "linux"
        }
    }

    val arch: String = System.getProperty("os.arch", "").lowercase().let {
        if (it.contains("aarch64") || it.contains("arm64")) "arm64" else "x86_64"
    }

    private fun fileName(name: String): String = when (os) {
        "windows" -> "$name.dll"
        "macos" -> "lib$name.dylib"
        else -> "lib$name.so"
    }

    /** Null once the library is loaded, otherwise what went wrong. */
    @Synchronized
    fun load(name: String): String? {
        if (loaded.containsKey(name)) return loaded[name]
        sweep()
        val file = fileName(name)
        val resource = "/native/$os/$arch/$file"
        val failure = try {
            val bytes = NativeLibrary::class.java.getResourceAsStream(resource)?.use { it.readBytes() }
            if (bytes == null) {
                "$resource is not inside this build of the program"
            } else {
                var last: String? = "no folder to unpack $file into"
                for (folder in folders()) {
                    val failed = tryLoad(folder, file, bytes) { paths[name] = it }
                    last = failed
                    if (failed == null) break
                }
                last
            }
        } catch (e: Throwable) {
            e.message ?: e.javaClass.simpleName
        }
        loaded[name] = failure
        return failure
    }

    private fun tryLoad(folder: File, file: String, bytes: ByteArray, onLoaded: (String) -> Unit = {}): String? {
        var copy: Path? = null
        return try {
            val suffix = "-" + file
            copy = if (os == "windows") {
                Files.createTempFile(folder.toPath(), PREFIX, suffix)
            } else {
                Files.createTempFile(
                    folder.toPath(), PREFIX, suffix,
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))
                )
            }
            Files.write(copy, bytes)
            System.load(copy.toAbsolutePath().toString())
            onLoaded(copy.toAbsolutePath().toString())
            null
        } catch (e: Throwable) {
            e.message ?: e.javaClass.simpleName
        } finally {
            // Mapped by now, or not loadable: the file is no longer needed.
            if (copy != null && os != "windows") runCatching { Files.deleteIfExists(copy) }
        }
    }

    /**
     * Where a copy may go. On Linux the runtime folder first, when it is
     * this user's: it is in memory. Some systems mount it so that nothing in
     * it can be loaded, so the temporary folder comes after it.
     */
    private fun folders(): List<File> {
        val list = ArrayList<File>()
        if (os == "linux") {
            val runtime = System.getenv("XDG_RUNTIME_DIR")?.takeIf { it.startsWith("/") }?.let { File(it) }
            if (runtime != null && runtime.isDirectory && runtime.canWrite() && ownedByMe(runtime)) list.add(runtime)
        }
        System.getProperty("java.io.tmpdir")?.let { File(it) }?.takeIf { it.isDirectory }?.let { list.add(it) }
        return list
    }

    private fun ownedByMe(folder: File): Boolean = runCatching {
        val owner = Files.getOwner(folder.toPath()).name
        owner == System.getProperty("user.name")
    }.getOrDefault(false)

    /**
     * Copies left by an earlier run: removed when nobody holds them any
     * more. A fresh one may belong to another copy of the program that is
     * starting right now, and is left alone.
     */
    private fun sweep() {
        val now = System.currentTimeMillis()
        for (folder in folders()) {
            val stale = folder.listFiles { f -> f.isFile && f.name.startsWith(PREFIX) } ?: continue
            for (f in stale) {
                if (now - f.lastModified() < FRESH_MS) continue
                runCatching { f.delete() }
            }
        }
    }

    private const val FRESH_MS = 60_000L
}
