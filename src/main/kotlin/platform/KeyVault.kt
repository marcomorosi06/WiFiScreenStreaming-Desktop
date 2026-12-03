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
import java.nio.file.StandardCopyOption
import java.security.SecureRandom

/*
 * Module: platform/keystore
 *
 * The archive key of WFSS, K_arch (section 6.2 of the specification): 32
 * random bytes that seal the archive of the pairs (the archive itself is
 * written by the native host). It never sits in a plain file:
 *  - Linux: one secret item of the Secret Service (GNOME Keyring,
 *    KWallet), as section 6.2 requires; without it WFSS does not start;
 *  - macOS: one item of the login Keychain, this device only;
 *  - Windows: sealed by DPAPI for this user, in the file archive.key next
 *    to the archive.
 * macOS and Windows are declared deviations (DEVIATIONS.md): the
 * specification knows only the Secret Service on the desktop. What none of
 * them protects against is written in section 39: a program running as
 * this user can ask the same keystore, as this program does.
 */

/** The JNI side of the keystore functions of wfss_input.c (Windows, macOS). */
object NativeVault {

    val ready: Boolean by lazy { !LinuxDesktop.isLinux && NativeLibrary.load("wfss_input") == null }

    @JvmStatic external fun nativeProtect(plain: ByteArray): ByteArray?
    @JvmStatic external fun nativeUnprotect(sealed: ByteArray): ByteArray?
    @JvmStatic external fun nativeKeychainLoad(): ByteArray?
    @JvmStatic external fun nativeKeychainStore(value: ByteArray): Boolean
    @JvmStatic external fun nativeKeychainDelete()
}

/** Where the archive lives and how its key is kept on this system. */
object DesktopArchive {

    private val os = System.getProperty("os.name", "").lowercase()
    private val random = SecureRandom()

    /** The directory of the archive (section 6.1). */
    fun dir(): File {
        val home = System.getProperty("user.home")
        return when {
            os.contains("win") -> File(System.getenv("LOCALAPPDATA") ?: "$home\\AppData\\Local", "wfss\\archive")
            os.contains("mac") -> File("$home/Library/Application Support/wfss/archive")
            else -> File(System.getenv("XDG_DATA_HOME")?.takeIf { it.isNotBlank() } ?: "$home/.local/share", "wifi-screen-streaming")
        }
    }

    /** What keeps the key, as the privacy page says it. */
    val label: String
        get() = when {
            os.contains("win") -> "Windows DPAPI (this user), in archive.key"
            os.contains("mac") -> "macOS Keychain (this device)"
            else -> "Secret Service (desktop keyring)"
        }

    /**
     * The key. A new one is made only when there is no archive yet; with an
     * archive and no key the archive cannot be read, and nothing is erased.
     */
    fun key(): ByteArray {
        val archiveExists = File(dir(), "archive").isFile
        load()?.let { return it }
        if (archiveExists) throw IllegalStateException("the key of the archive is not in $label: the archive cannot be read")
        val fresh = ByteArray(32).also { random.nextBytes(it) }
        if (!store(fresh)) {
            fresh.fill(0)
            throw IllegalStateException("$label did not take the key of the archive: WFSS does not start without it")
        }
        return fresh
    }

    /** Removes the key from the keystore: used when everything is erased. */
    fun forget() {
        when {
            os.contains("win") -> runCatching { Files.deleteIfExists(File(dir(), "archive.key").toPath()) }
            os.contains("mac") -> if (NativeVault.ready) runCatching { NativeVault.nativeKeychainDelete() }
            else -> if (WaylandNative.load()) runCatching { WaylandNative.nativeArchiveKeyClear() }
        }
    }

    private fun load(): ByteArray? = when {
        os.contains("win") -> {
            val f = File(dir(), "archive.key")
            if (!f.isFile || Files.isSymbolicLink(f.toPath())) {
                null
            } else {
                val raw = f.readBytes()
                if (raw.size > MAGIC.size && raw.copyOfRange(0, MAGIC.size).contentEquals(MAGIC) && NativeVault.ready) {
                    NativeVault.nativeUnprotect(raw.copyOfRange(MAGIC.size, raw.size))?.takeIf { it.size == 32 }
                } else {
                    null
                }
            }
        }
        os.contains("mac") -> if (NativeVault.ready) NativeVault.nativeKeychainLoad()?.takeIf { it.size == 32 } else null
        else -> if (WaylandNative.load()) WaylandNative.nativeArchiveKeyLoad()?.takeIf { it.size == 32 } else null
    }

    private fun store(key: ByteArray): Boolean = when {
        os.contains("win") -> {
            val sealed = if (NativeVault.ready) NativeVault.nativeProtect(key) else null
            if (sealed == null) {
                false
            } else {
                runCatching {
                    val d = dir().also { it.mkdirs() }
                    val tmp = File(d, "archive.key.tmp")
                    tmp.writeBytes(MAGIC + sealed)
                    Files.move(tmp.toPath(), File(d, "archive.key").toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                    true
                }.getOrDefault(false)
            }
        }
        os.contains("mac") -> NativeVault.ready && NativeVault.nativeKeychainStore(key)
        else -> WaylandNative.load() && WaylandNative.nativeArchiveKeyStore(key)
    }

    private val MAGIC = "WFSSDPA1".toByteArray(Charsets.US_ASCII)
}
