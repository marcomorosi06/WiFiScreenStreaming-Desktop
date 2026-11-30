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
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/*
 * Module: platform/keystore
 *
 * The identity key of this PC, encrypted at rest with the system's own
 * keystore (WssKeyVault in the core):
 *  - Windows: DPAPI, bound to this user (wfss_input.c);
 *  - macOS: a random wrapping key in the login Keychain, this device only;
 *  - Linux: a random wrapping key in the Secret Service (GNOME Keyring,
 *    KWallet), when the program was built with libsecret.
 * What it protects against: the key file copied off the disk, out of a
 * backup or a synchronised folder. What it does not: a program already
 * running as this user can ask the same keystore, as this program does.
 * Where no keystore is reachable the key stays a plain file only this user
 * may read, and the privacy page says so.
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

/** Windows DPAPI: the system seals the key for this user. */
private class DpapiVault : WssKeyVault {
    override val label = "Windows DPAPI (this user)"
    override val id = 1

    override fun seal(plain: ByteArray): ByteArray =
        NativeVault.nativeProtect(plain) ?: throw IllegalStateException("DPAPI did not seal the key")

    override fun open(sealed: ByteArray): ByteArray =
        NativeVault.nativeUnprotect(sealed) ?: throw IllegalStateException("DPAPI did not open the key")
}

/**
 * A random wrapping key kept by the system's keystore, and the identity
 * sealed with it by AES-256-GCM here. Used where the keystore stores
 * secrets rather than sealing data (Keychain, Secret Service).
 */
private class WrappedVault(
    override val label: String,
    override val id: Int,
    private val load: () -> ByteArray?,
    private val store: (ByteArray) -> Boolean,
    private val clear: () -> Unit
) : WssKeyVault {

    private val random = SecureRandom()

    private fun wrappingKey(create: Boolean): ByteArray {
        load()?.takeIf { it.size == 32 }?.let { return it }
        if (!create) throw IllegalStateException("the keystore has no key for this program")
        val fresh = ByteArray(32)
        random.nextBytes(fresh)
        if (!store(fresh)) {
            fresh.fill(0)
            throw IllegalStateException("the keystore did not take the key")
        }
        return fresh
    }

    override fun seal(plain: ByteArray): ByteArray {
        val key = wrappingKey(create = true)
        try {
            val iv = ByteArray(12).also { random.nextBytes(it) }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
            cipher.updateAAD(AAD)
            return iv + cipher.doFinal(plain)
        } finally {
            key.fill(0)
        }
    }

    override fun open(sealed: ByteArray): ByteArray {
        if (sealed.size < 12 + 16) throw IllegalStateException("the sealed key is too short")
        val key = wrappingKey(create = false)
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, sealed, 0, 12))
            cipher.updateAAD(AAD)
            return cipher.doFinal(sealed, 12, sealed.size - 12)
        } finally {
            key.fill(0)
        }
    }

    override fun forget() = clear()

    private companion object {
        val AAD = "wss identity at rest v1".toByteArray(Charsets.US_ASCII)
    }
}

object DesktopVault {

    /** The keystore of this system, or null where none can be used. */
    val current: WssKeyVault? by lazy { pick() }

    private fun pick(): WssKeyVault? {
        val os = System.getProperty("os.name", "").lowercase()
        return runCatching {
            when {
                os.contains("win") -> if (NativeVault.ready) DpapiVault() else null
                os.contains("mac") -> if (NativeVault.ready) {
                    WrappedVault(
                        "macOS Keychain (this device)", 2,
                        { NativeVault.nativeKeychainLoad() },
                        { NativeVault.nativeKeychainStore(it) },
                        { NativeVault.nativeKeychainDelete() }
                    )
                } else {
                    null
                }
                LinuxDesktop.isLinux -> if (WaylandNative.load()) {
                    WrappedVault(
                        "Secret Service (desktop keyring)", 3,
                        { WaylandNative.nativeSecretLoad() },
                        { WaylandNative.nativeSecretStore(it) },
                        { WaylandNative.nativeSecretClear() }
                    )
                } else {
                    null
                }
                else -> null
            }
        }.getOrNull()
    }
}
